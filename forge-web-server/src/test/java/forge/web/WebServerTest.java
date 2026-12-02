package forge.web;

import io.javalin.Javalin;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.util.concurrent.CompletableFuture;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.testng.Assert;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

public class WebServerTest {

    private Javalin app;
    private int port;
    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeClass
    public void start() {
        app = WebServer.create(new WebServer.Options(null)).start(0);
        port = app.port();
    }

    @AfterClass(alwaysRun = true)
    public void stop() {
        if (app != null) {
            app.stop();
        }
    }

    @Test
    public void healthReturnsOk() throws Exception {
        HttpResponse<String> res = client.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/health")).build(),
                HttpResponse.BodyHandlers.ofString());
        Assert.assertEquals(res.statusCode(), 200);
        Assert.assertTrue(res.body().contains("\"status\":\"ok\""), res.body());
        Assert.assertTrue(res.body().contains("\"games\":0"), "no games running: " + res.body());
    }

    @Test
    public void restartNoticeNeedsTheToken() throws Exception {
        // No RESTART_TOKEN_FILE in tests: nobody can announce a restart.
        HttpResponse<String> res = client.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/admin/restart-notice?seconds=300"))
                        .header("X-Restart-Token", "anything-at-all-long-enough").POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString());
        Assert.assertEquals(res.statusCode(), 403);
    }

    @Test
    public void allowedOriginsGateHealthAndWebSocket() throws Exception {
        Javalin locked = WebServer.create(new WebServer.Options(null, Set.of("https://commandquest.app"), "abc123")).start(0);
        try {
            String base = "localhost:" + locked.port();
            HttpResponse<String> ok = client.send(HttpRequest.newBuilder(URI.create("http://" + base + "/health"))
                    .header("Origin", "https://commandquest.app").build(), HttpResponse.BodyHandlers.ofString());
            Assert.assertEquals(ok.headers().firstValue("Access-Control-Allow-Origin").orElse(null), "https://commandquest.app");
            Assert.assertTrue(ok.body().contains("\"version\":\"abc123\""), ok.body());

            HttpResponse<String> other = client.send(HttpRequest.newBuilder(URI.create("http://" + base + "/health"))
                    .header("Origin", "https://evil.example").build(), HttpResponse.BodyHandlers.ofString());
            Assert.assertTrue(other.headers().firstValue("Access-Control-Allow-Origin").isEmpty());

            Assert.assertNotNull(client.newWebSocketBuilder().header("Origin", "https://commandquest.app")
                    .buildAsync(URI.create("ws://" + base + "/ws"), new WebSocket.Listener() { })
                    .get(5, TimeUnit.SECONDS));
            try {
                client.newWebSocketBuilder().header("Origin", "https://evil.example")
                        .buildAsync(URI.create("ws://" + base + "/ws"), new WebSocket.Listener() { })
                        .get(5, TimeUnit.SECONDS);
                Assert.fail("socket from a foreign origin was accepted");
            } catch (ExecutionException expected) {
                // refused at the upgrade
            }
        } finally {
            locked.stop();
        }
    }

    @Test
    public void webSocketAnswersPing() throws Exception {
        CompletableFuture<String> reply = new CompletableFuture<>();
        WebSocket ws = client.newWebSocketBuilder()
                .buildAsync(URI.create("ws://localhost:" + port + "/ws"), new WebSocket.Listener() {
                    @Override
                    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                        reply.complete(data.toString());
                        return null;
                    }
                })
                .get(5, TimeUnit.SECONDS);
        ws.sendText("{\"t\":\"ping\"}", true);
        Assert.assertEquals(reply.get(5, TimeUnit.SECONDS), "{\"t\":\"pong\"}");
        ws.sendClose(WebSocket.NORMAL_CLOSURE, "done");
    }

    /**
     * A server in a deploy slot answers under /<slot>/ too (the tunnel routes those to it) and says
     * which slot it is. Draining (a newer server took over) refuses new games with serverMoved and
     * reports it in /health; once it has no games it calls back (WebServer exits there).
     */
    @Test
    public void aSlotServerAnswersUnderItsSlotAndDrains() throws Exception {
        TestTokens tokens = new TestTokens();
        GameHub[] hub = new GameHub[1];
        Javalin b = WebServer.create(new WebServer.Options(null, Set.of(), "v2", tokens.auth(), 2, null, "b"), h -> hub[0] = h).start(0);
        try {
            String health = client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + b.port() + "/b/health")).build(),
                    HttpResponse.BodyHandlers.ofString()).body();
            Assert.assertTrue(health.contains("\"slot\":\"b\"") && health.contains("\"draining\":false"), health);
            // Asked under the other slot's path (the tunnel has no slot routes): it says it's b.
            String other = client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + b.port() + "/a/health")).build(),
                    HttpResponse.BodyHandlers.ofString()).body();
            Assert.assertTrue(other.contains("\"slot\":\"b\""), other);

            java.util.concurrent.BlockingQueue<String> inbox = new java.util.concurrent.LinkedBlockingQueue<>();
            WebSocket ws = client.newWebSocketBuilder()
                    .buildAsync(URI.create("ws://localhost:" + b.port() + "/b/ws"), new WebSocket.Listener() {
                        @Override
                        public CompletionStage<?> onText(WebSocket w, CharSequence data, boolean last) {
                            inbox.add(data.toString());
                            w.request(1);
                            return null;
                        }
                    })
                    .get(5, TimeUnit.SECONDS);
            ws.sendText("{\"t\":\"hello\",\"token\":\"" + tokens.valid("ana") + "\"}", true);
            Assert.assertTrue(inbox.poll(10, TimeUnit.SECONDS).contains("\"hello\""));

            CompletableFuture<Void> empty = new CompletableFuture<>();
            hub[0].drain(() -> empty.complete(null), 200);
            ws.sendText("{\"t\":\"start\",\"deck\":{}}", true);
            Assert.assertEquals(inbox.poll(10, TimeUnit.SECONDS), "{\"t\":\"serverMoved\"}");
            health = client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + b.port() + "/health")).build(),
                    HttpResponse.BodyHandlers.ofString()).body();
            Assert.assertTrue(health.contains("\"draining\":true"), health);
            empty.get(10, TimeUnit.SECONDS);
            ws.sendClose(WebSocket.NORMAL_CLOSURE, "done");
        } finally {
            b.stop();
        }
    }

    @Test
    public void drainNeedsTheToken() throws Exception {
        HttpResponse<String> res = client.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/admin/drain")).POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString());
        Assert.assertEquals(res.statusCode(), 403);
    }
}
