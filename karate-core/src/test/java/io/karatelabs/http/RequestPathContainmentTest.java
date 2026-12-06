package io.karatelabs.http;

import io.karatelabs.markup.RootResourceResolver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A request path names a file inside the served root and nothing else: a resolver prefix
 * (classpath:, file:) or an absolute path in the request must not reach outside the root.
 */
class RequestPathContainmentTest {

    @TempDir
    static Path outside;

    static InMemoryTestHarness harness(String root, String staticPrefix) {
        ServerConfig config = new ServerConfig()
                .sessionStore(new InMemorySessionStore())
                .devMode(true)
                .csrfEnabled(false)
                .staticPrefix(staticPrefix);
        return new InMemoryTestHarness(new ServerRequestHandler(config, new RootResourceResolver(root)));
    }

    static Path secret() throws Exception {
        Path file = outside.resolve("secret.html");
        if (!Files.exists(file)) {
            Files.writeString(file, "<div>outside-the-root</div>");
        }
        return file;
    }

    @Test
    void testClasspathPrefixDoesNotEscapeClasspathRootForTemplate() {
        HttpResponse response = harness("classpath:markup", "/pub/").get("/classpath:demo/form");
        assertNotEquals(200, response.getStatus());
        assertFalse(response.getBodyString().contains("main-form"));
    }

    @Test
    void testClasspathPrefixDoesNotEscapeClasspathRootForStatic() {
        HttpResponse response = harness("classpath:demo", "/").get("/classpath:logback-test.xml");
        assertNotEquals(200, response.getStatus());
        assertFalse(response.getBodyString().contains("<configuration"));
    }

    @Test
    void testFilePrefixDoesNotEscapeFileRoot() throws Exception {
        String abs = secret().toString().replace('\\', '/');
        String noExt = abs.substring(0, abs.length() - ".html".length());
        HttpResponse response = harness("", "/pub/").get("/file:" + (noExt.startsWith("/") ? "" : "/") + noExt);
        assertNotEquals(200, response.getStatus());
        assertFalse(response.getBodyString().contains("outside-the-root"));
    }

    @Test
    void testAbsolutePathDoesNotEscapeFileRoot() throws Exception {
        String abs = secret().toString().replace('\\', '/');
        String noExt = abs.substring(0, abs.length() - ".html".length());
        HttpResponse response = harness("", "/pub/").get("///" + (noExt.startsWith("/") ? noExt.substring(1) : noExt));
        assertNotEquals(200, response.getStatus());
        assertFalse(response.getBodyString().contains("outside-the-root"));
    }

    @Test
    void testFilesInsideRootStillServed() {
        InMemoryTestHarness harness = harness("classpath:demo", "/pub/");
        HttpResponse page = harness.get("/form");
        assertEquals(200, page.getStatus());
        assertTrue(page.getBodyString().contains("id=\"main-form\""));
        HttpResponse css = harness.get("/pub/app.css");
        assertEquals(200, css.getStatus());
        assertTrue(css.getBodyString().contains("font-family"));
    }

}
