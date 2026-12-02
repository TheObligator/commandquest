package forge.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import forge.util.MyRandom;
import io.javalin.Javalin;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.testng.Assert;
import org.testng.annotations.Test;

/**
 * A game saved as it's played comes back on a new server (a crash, or the Mac restarting): the player
 * signs in again, is back in their game, and is told it was restored.
 */
public class SavedGamesTest {

    private final ObjectMapper json = new ObjectMapper();

    private static final class Browser implements WebSocket.Listener {
        final BlockingQueue<String> inbox = new LinkedBlockingQueue<>();
        private final StringBuilder part = new StringBuilder();

        @Override
        public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
            part.append(data);
            if (last) {
                inbox.add(part.toString());
                part.setLength(0);
            }
            ws.request(1);
            return null;
        }
    }

    private JsonNode next(Browser b, String type, long timeoutMs) throws Exception {
        long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end) {
            String s = b.inbox.poll(500, TimeUnit.MILLISECONDS);
            if (s != null) {
                JsonNode m = json.readTree(s);
                if (m.path("t").asText().equals(type)) {
                    return m;
                }
            }
        }
        Assert.fail("no '" + type + "' message within " + timeoutMs + " ms");
        return null;
    }

    private static WebSocket connect(Javalin app, Browser b) throws Exception {
        return HttpClient.newHttpClient().newWebSocketBuilder()
                .buildAsync(URI.create("ws://localhost:" + app.port() + "/ws"), b).get(5, TimeUnit.SECONDS);
    }

    private static boolean saved(Path dir) throws Exception {
        if (!Files.isDirectory(dir)) {
            return false;
        }
        try (Stream<Path> games = Files.list(dir)) {
            return games.anyMatch(g -> Files.isRegularFile(g.resolve("game.json")));
        }
    }

    private static void copy(Path from, Path to) throws Exception {
        try (Stream<Path> all = Files.walk(from)) {
            for (Path p : all.toList()) {
                Path t = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) {
                    Files.createDirectories(t);
                } else {
                    Files.copy(p, t);
                }
            }
        }
    }

    @Test(timeOut = 300_000)
    public void aSavedGameComesBackOnANewServer() throws Exception {
        MyRandom.setRandom(new Random(12));
        TestTokens tokens = new TestTokens();
        Path root = Files.createTempDirectory("saves");
        Path first = root.resolve("a");
        Javalin a = WebServer.create(new WebServer.Options(null, Set.of(), null, tokens.auth(), 2), hub -> {
            hub.setReconnectGrace(Duration.ofSeconds(1));
            hub.saveGamesIn(first);
            hub.restoreSaved();
        }).start(0);
        Browser b = new Browser();
        WebSocket ws = connect(a, b);
        Javalin second = null;
        try {
            ws.sendText("{\"t\":\"hello\",\"token\":\"" + tokens.valid("ana") + "\"}", true);
            next(b, "hello", 10_000);
            ObjectNode start = json.createObjectNode();
            start.put("t", "start");
            start.put("name", "Ana");
            start.put("opponents", 1);
            ObjectNode d = start.putObject("deck");
            d.put("name", "Deck");
            ArrayNode cards = d.putArray("cards");
            cards.addObject().put("name", "Isamaru, Hound of Konda").put("quantity", 1).put("board", "commander");
            cards.addObject().put("name", "Plains").put("quantity", 99).put("board", "main");
            ws.sendText(json.writeValueAsString(start), true);

            // Play (keep, pass, answer) until the game has been saved at a quiet moment.
            long end = System.currentTimeMillis() + 120_000;
            int turn = 0;
            while (!saved(first) && System.currentTimeMillis() < end) {
                String s = b.inbox.poll(500, TimeUnit.MILLISECONDS);
                if (s == null) {
                    continue;
                }
                JsonNode m = json.readTree(s);
                switch (m.path("t").asText()) {
                    case "state" -> turn = m.path("view").path("turn").asInt();
                    case "prompt" -> {
                        if (m.path("ok").path("enabled").asBoolean(true)) {
                            ws.sendText("{\"t\":\"ok\"}", true);
                        }
                    }
                    case "ask" -> {
                        ObjectNode ans = json.createObjectNode();
                        ans.put("t", "answer");
                        ans.put("id", m.path("id").asInt());
                        ans.putArray("choice").add(m.path("selected").size() > 0 ? m.path("selected").get(0).asInt() : 0);
                        ws.sendText(json.writeValueAsString(ans), true);
                    }
                    default -> { }
                }
            }
            Assert.assertTrue(saved(first), "the game was saved");
            // What a crash leaves behind: the save as it is now.
            Path left = root.resolve("b");
            copy(first, left);
            ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye").get(5, TimeUnit.SECONDS);

            // A new server puts it back; Ana signs in and is in her game again.
            second = WebServer.create(new WebServer.Options(null, Set.of(), null, tokens.auth(), 2), hub -> {
                hub.saveGamesIn(left);
                hub.restoreSaved();
            }).start(0);
            String health = HttpClient.newHttpClient().send(
                    java.net.http.HttpRequest.newBuilder(URI.create("http://localhost:" + second.port() + "/health")).build(),
                    java.net.http.HttpResponse.BodyHandlers.ofString()).body();
            Assert.assertEquals(json.readTree(health).path("games").asInt(), 1, "the restored game counts: " + health);
            Browser b2 = new Browser();
            WebSocket ws2 = connect(second, b2);
            ws2.sendText("{\"t\":\"hello\",\"token\":\"" + tokens.valid("ana") + "\"}", true);
            Assert.assertTrue(next(b2, "hello", 30_000).path("game").asBoolean(), "back in a game");
            // The state and the notice that it was restored, in whichever order they come.
            JsonNode view = null;
            String notice = null;
            for (long until = System.currentTimeMillis() + 60_000; (view == null || notice == null) && System.currentTimeMillis() < until; ) {
                String s = b2.inbox.poll(500, TimeUnit.MILLISECONDS);
                if (s == null) {
                    continue;
                }
                JsonNode m = json.readTree(s);
                if (m.path("t").asText().equals("state") && view == null) {
                    view = m.path("view");
                } else if (m.path("t").asText().equals("notice")) {
                    notice = m.path("message").asText();
                }
            }
            Assert.assertNotNull(view, "the game");
            Assert.assertNotNull(notice, "told it was restored");
            Assert.assertTrue(notice.contains("restarted"), notice);
            Assert.assertEquals(view.path("players").get(0).path("name").asText(), "Ana");
            Assert.assertEquals(view.path("players").size(), 2);
            Assert.assertTrue(view.path("turn").asInt() >= 1 && view.path("turn").asInt() <= Math.max(1, turn), "the saved turn: " + view.path("turn") + " vs " + turn);
            ws2.sendClose(WebSocket.NORMAL_CLOSURE, "done");
        } finally {
            a.stop();
            if (second != null) {
                second.stop();
            }
        }
    }
}
