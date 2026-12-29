package net.whydah.sso;

import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.Test;

/** Every page a person sees must be laid out for a phone, not shown as a shrunken desktop page. */
public class MobileViewportTest {

    // Not pages for people: machine output, or old copies no controller returns.
    private static final Set<String> NOT_PAGES = Set.of("health.ftl", "json.ftl", "login.old.ftl", "login_old.ftl", "newuser.old.ftl");

    @Test
    public void everyPageHasAMobileViewport() throws IOException {
        List<String> missing;
        try (Stream<Path> files = Files.list(Path.of("src/main/resources/webapp/sso"))) {
            missing = files.filter(p -> p.toString().endsWith(".ftl"))
                    .filter(p -> !NOT_PAGES.contains(p.getFileName().toString()))
                    .filter(p -> {
                        try {
                            String t = Files.readString(p, StandardCharsets.UTF_8);
                            // pages built on the shared layout get it from _signin.ftl
                            return !t.contains("width=device-width") && !t.contains("<@si.page");
                        } catch (IOException e) {
                            return true;
                        }
                    })
                    .map(p -> p.getFileName().toString()).sorted().collect(Collectors.toList());
        }
        assertTrue("pages without <meta name=\"viewport\" content=\"width=device-width\">: " + missing, missing.isEmpty());
    }
}
