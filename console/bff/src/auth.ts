import * as oidc from "openid-client";
import {
  callback,
  check,
  context,
  salesforceClient,
  Issue,
  login,
  now,
  token,
  userId,
  type Actor,
  type Config,
} from "./core.ts";
import { identity } from "./salesforce.ts";

export const uiRoute =
  /^\/console\/(?:(?:erp|hub|transactions|proofs|playground|scenarios|settings)(?:\/[a-zA-Z0-9_-]{1,96}){0,2}\/?)?$/;
type State = {
  state: string;
  nonce: string;
  verifier: string;
  returnTo: string;
  until: number;
};
export type Login = {
  actor: Actor;
  csrf: string;
  checked: number;
  idle: number;
  until: number;
  checking?: Promise<void>;
};
export function auth(cfg: Config) {
  const pre = new Map<string, State>(),
    sessions = new Map<string, Login>();
  const client = new oidc.Configuration(
    {
      issuer: login,
      authorization_endpoint: login + "/services/oauth2/authorize",
      token_endpoint: login + "/services/oauth2/token",
      jwks_uri: login + "/id/keys",
    },
    cfg.clientId,
    { id_token_signed_response_alg: "RS256", client_secret: cfg.secret },
    oidc.ClientSecretPost(cfg.secret),
  );
  oidc.enableNonRepudiationChecks(client);
  client[oidc.customFetch] = async (url, options) => {
    const headers = new Headers(options.headers);
    headers.set("Sforce-Call-Options", salesforceClient);
    return fetch(url, {
      ...options,
      body:
        options.body instanceof Uint8Array
          ? new Uint8Array(options.body)
          : options.body,
      headers,
      redirect: "error",
      signal: AbortSignal.timeout(12000),
    });
  };
  async function start(returnTo: string) {
    check(uiRoute.test(returnTo));
    const state = token(),
      nonce = token(),
      verifier = oidc.randomPKCECodeVerifier(),
      key = token();
    pre.set(key, { state, nonce, verifier, returnTo, until: now() + 300000 });
    const params = {
      response_type: "code",
      scope: "openid api",
      redirect_uri: callback,
      code_challenge_method: "S256",
      code_challenge: await oidc.calculatePKCECodeChallenge(verifier),
      state,
      nonce,
    };
    return { key, url: oidc.buildAuthorizationUrl(client, params).href };
  }
  async function end(key: string) {
    const s = sessions.get(key);
    sessions.delete(key);
    if (s)
      await fetch(login + "/services/oauth2/revoke", {
        method: "POST",
        body: new URLSearchParams({ token: s.actor.access }),
        headers: { "Sforce-Call-Options": salesforceClient },
        redirect: "error",
        signal: AbortSignal.timeout(3000),
      }).catch(() => undefined);
  }
  async function finish(key: string, url: URL) {
    const pending = pre.get(key);
    pre.delete(key);
    check(
      pending &&
        pending.until > now() &&
        url.searchParams.get("state") === pending.state,
      403,
      "Sign-in expired",
    );
    const grant = await oidc.authorizationCodeGrant(client, url, {
      expectedState: pending.state,
      expectedNonce: pending.nonce,
      pkceCodeVerifier: pending.verifier,
      idTokenExpected: true,
    });
    const sub = grant.claims()?.sub;
    check(
      typeof sub === "string" && grant.instance_url === cfg.instance,
      403,
      "Unexpected Salesforce instance",
    );
    const subject = new URL(sub);
    const [, prefix, org, id] = subject.pathname.split("/");
    check(
      [login, cfg.instance].includes(subject.origin) &&
        prefix === "id" &&
        org === cfg.org,
      403,
      "Unexpected Salesforce identity",
    );
    const actor: Actor = {
      id: userId.parse(id),
      role: "viewer",
      username: "",
      access: grant.access_token,
    };
    Object.assign(actor, await identity(context(cfg, actor)));
    const session = token();
    sessions.set(session, {
      actor,
      csrf: token(),
      checked: now(),
      idle: now() + 1800000,
      until: now() + 28800000,
    });
    return { session, returnTo: pending.returnTo };
  }
  async function verify(key: string, write = false) {
    const s = sessions.get(key);
    check(s && s.idle > now() && s.until > now(), 401, "Session expired");
    if (write || s.checked + 60000 <= now() || s.checking) {
      s.checking ??= identity(context(cfg, s.actor))
        .then((me) => {
          check(
            me.role === s.actor.role && me.username === s.actor.username,
            401,
          );
          s.checked = now();
        })
        .catch(() => {
          void end(key);
          throw new Issue(401, "Sign in again");
        })
        .finally(() => {
          delete s.checking;
        });
      await s.checking;
    }
    check(sessions.get(key) === s, 401);
    return s;
  }
  function clean() {
    for (const [key, v] of pre) if (v.until <= now()) pre.delete(key);
    for (const [key, s] of sessions)
      if (s.idle <= now() || s.until <= now()) void end(key);
  }
  return { start, end, finish, verify, clean, sessions };
}
