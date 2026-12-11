---
name: ssologinwebapp-hazelcast-distributed-maps
description: Explains HazelcastMapHelper (src/main/java/net/whydah/sso/utils/HazelcastMapHelper.java) — the embedded (not client-mode) Hazelcast instance every SSOLoginWebApp JVM starts, how `register()` namespaces IMaps by an AWS-tag-derived prefix, and the unused leader-election helpers. Use this when touching HazelcastMapHelper itself, adding a new IMap via `register(...)`, changing hazelcast.xml / aws_hazelcast.xml, debugging nodes that can't see each other's map entries, or deciding whether to use `isLeader()`/`localMember()`/`getClusterMembers()` for a new scheduled/singleton job.
---

# HazelcastMapHelper: the clustering mechanism, not what's stored in it

This is about the distributed-map *plumbing* in
`src/main/java/net/whydah/sso/utils/HazelcastMapHelper.java` itself — instance
creation, namespacing, membership. What actually gets stored (session data, CSRF
tokens, redirect URIs) is covered by the sessiondao-singleton and
multi-instance-session-handling skills; this one is about the mechanism those
build on.

## 1. Every JVM starts its own embedded instance — no client/server split

```java
hazelcastInstance = Hazelcast.newHazelcastInstance();
```

(`HazelcastMapHelper.java:45`, inside a `static {}` block). This is a full
embedded Hazelcast member, not `HazelcastClient`. Every SSOLoginWebApp process —
including a developer's laptop — stands up as a peer member and tries to join a
cluster per whatever join config is on the classpath. There's no separate
Hazelcast server to point at; "the cluster" *is* the set of running app JVMs.

The commented-out code right above it (`:27-44`) would have loaded an explicit
config from `-Dhazelcast.config=<path>` via `XmlConfigBuilder`, with the no-arg
constructor only as a fallback. That whole branch is dead — it's entirely
commented out, so the system property is never read. The no-arg constructor is
the only path that runs, which means **Hazelcast's own classpath-scanning
convention** decides config, not anything this app does explicitly.

## 2. Only one of three `hazelcast*.xml` files is actually live

The repo root has three XML files that look like Hazelcast config, but
`Hazelcast.newHazelcastInstance()` with no args only auto-discovers a resource
literally named `hazelcast.xml` on the classpath (`src/main/resources/`, since
there's no custom `<resources>` block in `pom.xml`):

| File | On classpath? | Live? |
|---|---|---|
| `src/main/resources/hazelcast.xml` | yes | **yes — this is the one that runs** |
| `src/main/resources/aws_hazelcast.xml` | yes (wrong filename for auto-discovery) | no |
| `./hazelcast.xml` (repo root) | no (not under `src/main/resources`) | no |

`aws_hazelcast.xml` and the root `hazelcast.xml` would only matter if the
commented-out `-Dhazelcast.config` loading in §1 were restored. As the code
stands, editing either of them does nothing; if you need to change join
behavior, edit `src/main/resources/hazelcast.xml`.

## 3. The AWS tag becomes the map-name prefix — and it's "prod" even locally

```java
AwsConfig awsConfig = hazelcastInstance.getConfig().getNetworkConfig().getJoin().getAwsConfig();
if(awsConfig!=null) {
    tag = awsConfig.getProperty("tag-value")!=null?awsConfig.getProperty("tag-value"):"";
} else {
    tag = "local";
}
```
(`HazelcastMapHelper.java:48-57`)

`getAwsConfig()` never returns `null` — Hazelcast always hands back an `AwsConfig`
object, just with `enabled="false"` when join-by-AWS isn't turned on. So the
`else { tag = "local" }` branch is dead code; it can't execute via this path.

The live `src/main/resources/hazelcast.xml` has AWS join disabled
(`<aws enabled="false">`) but still carries `<tag-key>hazelcast-bacao</tag-key>`
and `<tag-value>prod</tag-value>`. Result: **every JVM running against this
config — including a plain local/dev run with AWS join off — namespaces its maps
with the `prod_` prefix**, because `tag` is read from `tag-value` regardless of
whether `enabled` is true. `register("csrftokens_map")` in `SessionDao.java:105`
ends up as `getMap("prod_csrftokens_map")`. If you ever add a real "local" or
"staging" tag, you must give it its own `tag-value` in this file — the fallback
string literally cannot be reached.

Practical implication: if a second, unrelated environment is ever tagged `prod`
and both happen to multicast/AWS-join into visibility of each other, they'd
silently share the same IMap names. The isolation this app relies on is "AWS
security-group + tag match", not anything in `HazelcastMapHelper` itself.

## 4. `register()` — namespacing + optional listener, called from field initializers

```java
public static IMap register(String name, MapListener listener) {
    IMap result = hazelcastInstance.getMap(tag + "_" + name);
    if(listener!=null) { result.addEntryListener(listener, true); }
    return result;
}
public static IMap register(String name) { return register(name, null); }
```
(`HazelcastMapHelper.java:60-72`)

Every current call site passes `listener = null` — no `MapListener` is actually
registered anywhere in this codebase today (`grep -rn "register(" src/main/java`
turns up only the two-arg overload's own delegation). The listener parameter is
exercised by nothing; if you add one, this is the only entry point that wires it
up (`addEntryListener(listener, true)` — `true` means include values, not just
keys, in the events).

Two different wiring shapes exist for the same helper:
- `AzureSessionManagementHelper` / `GoogleSessionManagementHelper` /
  `WhydahOAuthSessionManagementHelper` call `register(...)` in **static** field
  initializers with a fixed literal name (e.g. `"sso_aad_auth_sessions"`) — one
  shared map per provider per JVM, resolved once at class-load.
- `net.whydah.sso.authentication.oidc.SessionManagementHelper` (the generic OIDC
  path) calls `register(provider + "sso_oidc_auth_sessions")` from an
  **instance**-level init, so each configured generic-OIDC `provider` gets its
  own distinctly-named map instead of sharing one.

If you add a new IMap-backed feature, decide which shape you actually want
before copy-pasting — a static field gives you one global map; folding the
provider/instance name into the string gives you one map per logical tenant.

## 5. No TTL is configured in Hazelcast — expiry is always a manual full-map scan

`src/main/resources/hazelcast.xml` has no `<map>` block at all, so no
`time-to-live-seconds`/`max-idle-seconds` eviction exists on any of these IMaps.
Every expiry you'll find (`AzureSessionManagementHelper.removeExpiredSessions()`,
`removeStateFromSession()`, `SessionDao.cleanUpRedirectURIMap()`) is hand-rolled:
iterate `entrySet()`, compare a stored timestamp to `System.currentTimeMillis()`,
`remove()` the stale ones. These scans run on the request hot path (e.g.
`removeStateFromSession` runs on *every* state validation, not on a background
timer), so the cost of letting an IMap grow large is a full deserialize-and-scan
per request, not a background sweep. If you're adding entries to one of these
maps, use `IMap.put(key, value, ttl, TimeUnit)` instead of copying the manual-scan
pattern — the helper itself doesn't push you toward the native TTL API.

## 6. Values must stay `Serializable` — no Portable/IdentifiedDataSerializable is configured

Nothing in `hazelcast.xml` or in Java registers a `SerializerConfig`/portable
factory. Every value class stored in one of these maps (`AzureSessionData`,
`GoogleSessionData`, `WhydahOauthSessionData`,
`net.whydah.sso.authentication.oidc.SessionData`, `StateData`) relies on plain
`implements Serializable` on itself or its `BaseSessionData` parent. Adding a
field of a non-serializable type to any of these breaks serialization only at
`put()` time (a `NotSerializableException` at runtime), not at compile time —
there's no fast-fail here.

## 7. `isLeader()` / `localMember()` / `getClusterMembers()` are defined but unused — and `isLeader()` has a quirk

```java
public static boolean isLeader() {
    Iterator<HazelcastInstance> iter = Hazelcast.getAllHazelcastInstances().iterator();
    if (iter.hasNext()) {
        HazelcastInstance instance = iter.next();
        return instance.getCluster().getMembers().iterator().next().localMember();
    } else {
        return true; // standalone mode
    }
}
```
(`HazelcastMapHelper.java:83-92`)

As of this checkout, `grep -rn "isLeader\|localMember\|getClusterMembers\|getHazelcastInstance" src/main/java`
finds these four public methods defined in `HazelcastMapHelper` itself and
**called from nowhere else in the app** — no scheduled job in `SessionDao` or
elsewhere currently guards itself with `isLeader()`. They exist as available API,
not wired-up behavior; don't assume some cron is already leader-gated just
because this helper exists.

If you do wire one up, note two things about `isLeader()` specifically:
- It reads the *static, JVM-wide* `Hazelcast.getAllHazelcastInstances()` instead
  of this class's own `hazelcastInstance` field. In this app there's normally
  only one embedded instance per JVM, so it happens to agree, but if another
  class ever starts a second embedded `HazelcastInstance` in the same process,
  `isLeader()` would pick "whichever instance iteration returns first", not
  necessarily `HazelcastMapHelper`'s own.
- "Leader" here means "the oldest member is this member" — it relies on
  Hazelcast's convention that `cluster.getMembers()` iterates oldest-first, not
  on any explicit lock/election API (no `ICountDownLatch`/`FencedLock`/
  `ILock` is used anywhere in this class). It's a cheap convention-based check,
  not a strongly-consistent leader election — fine for "only one node runs this
  cron," not safe for anything that needs a real mutual-exclusion guarantee
  during a split-brain or fast rejoin.

## Dependency versions, for context

`com.hazelcast:hazelcast:4.2.8` + `com.hazelcast:hazelcast-aws:3.4` (`pom.xml`).
The 4.x package layout is why imports are `com.hazelcast.cluster.Member` and
`com.hazelcast.map.IMap`/`com.hazelcast.map.listener.MapListener` rather than the
3.x `com.hazelcast.core.*` locations — don't "fix" those imports back to
`com.hazelcast.core` if you see older Hazelcast examples online.
