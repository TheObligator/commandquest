/* eslint-disable */
/**
 * Generated `api` utility.
 *
 * THIS CODE IS AUTOMATICALLY GENERATED.
 *
 * To regenerate, run `npx convex dev`.
 * @module
 */

import type * as account from "../account.js";
import type * as auth from "../auth.js";
import type * as changelog from "../changelog.js";
import type * as combos from "../combos.js";
import type * as crons from "../crons.js";
import type * as decks from "../decks.js";
import type * as feedback from "../feedback.js";
import type * as folders from "../folders.js";
import type * as http from "../http.js";
import type * as importDeck from "../importDeck.js";
import type * as model_account from "../model/account.js";
import type * as model_changelog from "../model/changelog.js";
import type * as model_deckRules from "../model/deckRules.js";
import type * as model_feedback from "../model/feedback.js";
import type * as model_folderRules from "../model/folderRules.js";
import type * as model_importers from "../model/importers.js";
import type * as model_packageRules from "../model/packageRules.js";
import type * as model_replays from "../model/replays.js";
import type * as model_richText from "../model/richText.js";
import type * as model_sharing from "../model/sharing.js";
import type * as model_spellbook from "../model/spellbook.js";
import type * as model_tables from "../model/tables.js";
import type * as packages from "../packages.js";
import type * as replays from "../replays.js";
import type * as settings from "../settings.js";
import type * as sharing from "../sharing.js";
import type * as signinHandoff from "../signinHandoff.js";
import type * as social from "../social.js";
import type * as stops from "../stops.js";
import type * as tables from "../tables.js";
import type * as users from "../users.js";

import type {
  ApiFromModules,
  FilterApi,
  FunctionReference,
} from "convex/server";

declare const fullApi: ApiFromModules<{
  account: typeof account;
  auth: typeof auth;
  changelog: typeof changelog;
  combos: typeof combos;
  crons: typeof crons;
  decks: typeof decks;
  feedback: typeof feedback;
  folders: typeof folders;
  http: typeof http;
  importDeck: typeof importDeck;
  "model/account": typeof model_account;
  "model/changelog": typeof model_changelog;
  "model/deckRules": typeof model_deckRules;
  "model/feedback": typeof model_feedback;
  "model/folderRules": typeof model_folderRules;
  "model/importers": typeof model_importers;
  "model/packageRules": typeof model_packageRules;
  "model/replays": typeof model_replays;
  "model/richText": typeof model_richText;
  "model/sharing": typeof model_sharing;
  "model/spellbook": typeof model_spellbook;
  "model/tables": typeof model_tables;
  packages: typeof packages;
  replays: typeof replays;
  settings: typeof settings;
  sharing: typeof sharing;
  signinHandoff: typeof signinHandoff;
  social: typeof social;
  stops: typeof stops;
  tables: typeof tables;
  users: typeof users;
}>;

/**
 * A utility for referencing Convex functions in your app's public API.
 *
 * Usage:
 * ```js
 * const myFunctionReference = api.myModule.myFunction;
 * ```
 */
export declare const api: FilterApi<
  typeof fullApi,
  FunctionReference<any, "public">
>;

/**
 * A utility for referencing Convex functions in your app's internal API.
 *
 * Usage:
 * ```js
 * const myFunctionReference = internal.myModule.myFunction;
 * ```
 */
export declare const internal: FilterApi<
  typeof fullApi,
  FunctionReference<any, "internal">
>;

export declare const components: {};
