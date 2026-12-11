---
name: ssologinwebapp-windows-service-packaging
description: Explains how `appassembler-maven-plugin` generates the Windows NT service daemon (Java Service Wrapper / `wrapper.exe`/`wrapper.dll`/`wrapper.conf`) for SSOLoginWebApp, and that the static `wrapper.exe`/`wrapper.dll`/`wrapper.conf` checked in under `src/main/service/` plus `src/main/assembly/winservice.xml` are a dead, pre-2014 packaging path not wired into the pom. Use this when touching the `appassembler-maven-plugin` block in pom.xml, debugging why the generated Windows service zip has the wrong main class/service name, or deciding whether `src/main/service/` needs to be updated or can be deleted.
---

# Windows service packaging (appassembler-maven-plugin)

This repo produces a Windows NT service install via the Java Service Wrapper (Tanuki
`wrapper.exe`), but there are **two** candidate code paths for it in the tree and only
one is actually live. Don't update the dead one and assume it does anything.

## The live path: `appassembler-maven-plugin` + `assembly.xml`

In `pom.xml` (~line 414-490), the `org.codehaus.mojo:appassembler-maven-plugin` (v1.8.1)
runs its `generate-daemons` goal at the `package` phase with a single `jsw` (Java
Service Wrapper) daemon:

- `mainClass` = `net.whydah.sso.ServerRunner` (real class at
  `src/main/java/net/whydah/sso/ServerRunner.java` — confirmed this is correct; don't
  confuse it with the stale reference below).
- `repositoryLayout=flat`, `target=${project.build.directory}` → output lands at
  `target/jsw/${project.name}/` (`project.name` = `SSOLoginWebApp`).
- Only `windows-x86-64` is generated (the `windows-x86-32` include is commented out).
- Generator-level `<property>` overrides bake these into the generated
  `conf/wrapper.conf`:
  - `wrapper.logfile` → `logs/wrapper.log`
  - `wrapper.console.title`, `wrapper.ntservice.name`, `wrapper.ntservice.displayname`
    → all set to `${service.name}`, which resolves to **`Whydah-SSOLoginWebApp`**
    (defined in `<properties>` near the top of pom.xml).
  - `configuration.directory.in.classpath.first` → `config_override`
  - `set.default.REPO_DIR` → `lib`
- JVM settings: `initialMemorySize=32M`, `maxMemorySize=512M`, plus
  `-DIAM_MODE=PROD` and `-DIAM_CONFIG=config_override/ssologinservice.PROD.properties`
  as extra arguments (also two now-pointless `-XX:*PermSize` flags left over from
  pre-Java-8 JVMs — harmless no-ops on Java 21, but don't add new PermSize tuning here).

Immediately after, the `maven-assembly-plugin` execution `assemble-zip` (~line 491)
uses `src/main/assembly/assembly.xml`, which zips up
`${project.build.directory}/jsw/${project.name}` (the appassembler output — this is
where the real `wrapper.exe`/`wrapper.dll`/generated `wrapper.conf` come from, supplied
by the plugin itself, not from `src/main/service/`) plus
`src/main/assembly/config_override/` and some `config_examples`. **This is the zip that
actually ships.**

To change the Windows service's name, display name, log path, memory, or main class:
edit the `appassembler-maven-plugin` `<daemon>` block in pom.xml, not anything under
`src/main/service/`.

## The dead path: `src/main/service/` + `winservice.xml`

`src/main/service/` contains a hand-maintained, pre-built set of Windows service
artifacts:

```
src/main/service/
  bin/wrapper.exe, bin/wget.exe
  conf/wrapper.conf
  lib/wrapper.dll
  update.bat
```

There is a matching descriptor, `src/main/assembly/winservice.xml`, which packages
these static files plus the shaded jar (`${project.build.finalName}.jar`) into a
`${project.name}/` base directory — a structure that assumes `wrapper.conf`'s
`wrapper.java.classpath.2=../SSOLoginWebApp-2.0-RC-2.jar` points at a jar sitting next
to `conf/`.

**Neither `winservice.xml` nor `src/main/service/` is referenced anywhere in
`pom.xml`.** Grep confirms it: only `assembly.xml` appears in the `<descriptors>` list.
`git log` on `src/main/service/` shows its last touch was 2014-10-16 ("some cleanup of
old stuff") — over a decade of drift. Evidence it's stale, not just unused:

- `conf/wrapper.conf` hardcodes `wrapper.app.parameter.1=no.whydah.sso.service.ServerRunner`
  and classpath entry `../SSOLoginWebApp-2.0-RC-2.jar` — both the package
  (`no.whydah.sso.service`) and version (`2.0-RC-2`) predate the current
  `net.whydah.sso.ServerRunner` / `2.31.20-SNAPSHOT` (pom.xml line 5).
- `wrapper.name`/`wrapper.displayname` there are `SSOLoginWebApp`, not the
  `Whydah-SSOLoginWebApp` service name the live appassembler config actually produces.
- `lib/` has `wrapper.dll` but no `wrapper.jar` (needed by
  `wrapper.java.mainclass=org.tanukisoftware.wrapper.WrapperSimpleApp`), so this
  directory wouldn't even run as-is if invoked directly.

Treat `src/main/service/` and `winservice.xml` as historical artifacts. If a task asks
you to "fix the Windows service config" by editing files in `src/main/service/`, that
change will have **no effect on the real build output** — point back to the
`appassembler-maven-plugin` block instead. Don't resurrect this path without first
checking with whoever owns the repo; appassembler already covers the same ground more
maintainably.

## Building and inspecting the output

```bash
mvn clean package
ls target/jsw/SSOLoginWebApp/          # bin/, conf/wrapper.conf, lib/, the service jar
unzip -l target/SSOLoginWebApp-*.zip   # final shipped layout (from assembly.xml)
```

`target/jsw/SSOLoginWebApp/conf/wrapper.conf` is the one that reflects reality — read
that one when debugging the generated service, not `src/main/service/conf/wrapper.conf`.
