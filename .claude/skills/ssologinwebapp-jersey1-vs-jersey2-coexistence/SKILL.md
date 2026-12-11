---
name: ssologinwebapp-jersey1-vs-jersey2-coexistence
description: Covers the fact that pom.xml declares two unrelated JAX-RS client stacks side by side — com.sun.jersey:jersey-client 1.19.4 (actively used) and org.glassfish.jersey.core:jersey-client 2.47 (unused dead weight since 2016) — and what that means for new HTTP-client code or a dependency bump. Use this before adding a new outbound HTTP client call in this repo, before touching any file importing com.sun.jersey.*, or before changing/removing either jersey-client version in pom.xml.
---

# Jersey 1 vs Jersey 2 coexistence in SSOLoginWebApp

`pom.xml` declares two independent JAX-RS client implementations as direct
dependencies, in the same `<dependencies>` block:

```xml
<dependency>
    <groupId>com.sun.jersey</groupId>
    <artifactId>jersey-client</artifactId>
    <version>${jersey.version}</version>   <!-- 1.19.4 -->
</dependency>
<dependency>
    <groupId>org.glassfish.jersey.core</groupId>
    <artifactId>jersey-client</artifactId>
    <version>2.47</version>
</dependency>
```

These are not two versions of the same library — they're different groupIds,
different package namespaces, and different generations of JAX-RS entirely.

## Jersey 1 (`com.sun.jersey`) is the one actually in use

Five classes under `src/main/java/net/whydah/sso/` import
`com.sun.jersey.api.client.{Client,ClientResponse,WebResource}` (and in one case
`com.sun.jersey.core.util.{MultivaluedMapImpl,Base64}`):

- `authentication/whydah/clients/WhydahServiceClient.java`
- `dao/PersonaServiceHelper.java`
- `useradmin/NewUserController.java`
- `useradmin/PasswordChangeController.java`
- `useradmin/PasswordChangeToken.java`

The pattern is always the same static-client-plus-`WebResource` style, e.g. in
`PasswordChangeController`:

```java
private static final Client uasClient = Client.create();
...
WebResource uasWR = uasClient.resource(uasServiceUri)
        .path(SessionDao.instance.getServiceClient().getMyAppTokenID() + "/auth/password/reset/username/" + username);
ClientResponse uasResponse = uasWR.type(MediaType.APPLICATION_JSON).post(ClientResponse.class);
if (uasResponse.getStatus() != ClientResponse.Status.OK.getStatusCode()) { ... }
```

Note the `MediaType`/`UriBuilder` imports in these files come from
`javax.ws.rs.core.*` (JSR-311, pulled in transitively as
`javax.ws.rs:jsr311-api:1.1.1` via `com.sun.jersey:jersey-core:1.19.4`) — **not**
from `jakarta.ws.rs`. If you're adding a new method to one of these classes, keep
using `javax.ws.rs.core.MediaType`/`UriBuilder` and `Client.create()` to match the
existing call sites; don't reach for `jakarta.ws.rs.client.*` in the same class.

## Jersey 2 (`org.glassfish.jersey.core`) has zero usages in this repo

A repo-wide grep for `org.glassfish.jersey` and `jakarta.ws.rs` across
`src/main/java` and `src/test` returns nothing. The dependency resolves fine
(`org.glassfish.jersey.core:jersey-client:2.47` pulls in
`org.glassfish.jersey.core:jersey-common:2.47` as its one transitive dependency,
confirmed via `mvn dependency:tree`), it's just never imported anywhere.

`git log -G"glassfish.jersey.core" -- pom.xml` shows it was added in commit
`4a0f5e1` ("cleanup of some properties", 2016-04-25) at version `2.22.2`, and has
only had its version number bumped since (now `2.47`, presumably by automated
vulnerability-fix PRs like the ones that touch other pins in this pom) — a decade
of dependency churn on an artifact nothing calls. Don't assume it's there because
something needs it; assume it's there because nobody removed it when a Jersey 2
migration was planned but never finished.

## What this means in practice

- **Adding a new outbound HTTP call?** Check which of the two client libraries the
  *file you're editing* already imports and stay consistent with it — don't
  introduce a `jakarta.ws.rs`/Jersey 2 call into a class that otherwise uses
  `com.sun.jersey`, and vice versa. Mixing both inside one class is the fastest way
  to get `javax.ws.rs.core.MediaType` vs `jakarta.ws.rs.core.MediaType` import
  confusion, since the two packages look nearly identical but aren't interchangeable.
- **No shade-plugin relocation or exclusion targets Jersey.** The
  `maven-shade-plugin` config in `pom.xml` only filters `META-INF/*.{SF,DSA,RSA}`
  and excludes `junit:junit` — it does nothing special for either Jersey stack, so
  the built uber-jar currently bundles both full client stacks (plus
  `jersey-common` for the unused Jersey 2 one) with no relocation. They don't
  collide at the class level today only because `com.sun.jersey`/`javax.ws.rs` and
  `org.glassfish.jersey`/`jakarta.ws.rs` are different package namespaces — but
  don't take that as a sign the coexistence is intentional or load-bearing.
- **Touching dependency versions here?** A security-fix PR that bumps
  `org.glassfish.jersey.core:jersey-client`'s version (as has happened repeatedly)
  is bumping dead weight, not live code — verify with the same grep above before
  assuming it needs careful regression testing. Conversely, bumping
  `com.sun.jersey:jersey-client` / `${jersey.version}` **does** need regression
  testing against the five files above, since that's the one actually serving
  requests (password reset/change, new-user creation, persona service, the
  Whydah auth client itself).
- **If you're the one finally doing the Jersey-1-to-2 migration**: the real
  surface is exactly those five files, all under `src/main/java/net/whydah/sso/`,
  all using the `Client.create()` → `.resource(uri).path(...)` →
  `.type(MediaType...).post/get(ClientResponse.class, ...)` → `.getStatus()` idiom.
  There is no existing Jersey 2 code in this repo to imitate or extend — you'd be
  starting the client-side migration from zero, with the dependency already
  sitting in `pom.xml` since 2016 waiting for it.
