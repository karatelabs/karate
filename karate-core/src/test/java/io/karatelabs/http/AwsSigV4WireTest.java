/*
 * The MIT License
 *
 * Copyright 2025 Karate Labs Inc.
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
 * THE SOFTWARE.
 */
package io.karatelabs.http;

import io.karatelabs.common.Resource;
import io.karatelabs.core.HttpRunEvent;
import io.karatelabs.core.PerfEvent;
import io.karatelabs.core.PerfHook;
import io.karatelabs.core.RunEventType;
import io.karatelabs.core.Runner;
import io.karatelabs.core.ScenarioRuntime;
import io.karatelabs.core.StepRunEvent;
import io.karatelabs.core.Suite;
import io.karatelabs.core.SuiteResult;
import io.karatelabs.gherkin.Feature;
import io.karatelabs.js.JavaInvokable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The SigV4 signature is valid for the bytes that reach a socket: the server and the verifier below share no code with
 * the handler. A wire string holds one char per byte (ISO-8859-1).
 */
class AwsSigV4WireTest {

    static final String SECRET = "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY";
    static final Pattern AUTH = Pattern.compile("AWS4-HMAC-SHA256 Credential=([^/]+)/(\\d{8})/([^/]+)/([^/]+)/aws4_request, ?"
            + "SignedHeaders=([^,]+), ?Signature=([0-9a-f]{64})");

    // ---------------------------------------------------------------- verifier

    record Wire(String method, String target, List<String[]> headers, byte[] body) {

        List<String> values(String name) {
            return headers.stream().filter(h -> h[0].equalsIgnoreCase(name)).map(h -> h[1]).toList();
        }

        String first(String name) {
            List<String> values = values(name);
            return values.isEmpty() ? null : values.get(0).trim();
        }
    }

    static String encode(String bytes, boolean keepSlash) {
        StringBuilder sb = new StringBuilder();
        for (char c : bytes.toCharArray()) {
            if (c > 0xff) {
                throw new IllegalStateException("not a wire string: " + bytes);
            }
            boolean plain = c < 0x80 && (Character.isLetterOrDigit(c) || "-_.~".indexOf(c) >= 0);
            sb.append(plain || keepSlash && c == '/' ? "" + c : String.format("%%%02X", (int) c));
        }
        return sb.toString();
    }

    static String decode(String s, boolean plusIsSpace) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%') {
                sb.append((char) Integer.parseInt(s.substring(i + 1, i + 3), 16));
                i += 2;
            } else {
                sb.append(c == '+' && plusIsSpace ? ' ' : c);
            }
        }
        return sb.toString();
    }

    /** How the path of an s3 request and a raw '+' in a query are read; the spec leaves room on both. */
    record Mode(boolean s3Reencoded, boolean plusIsSpace) {
    }

    static final Mode AS_SENT = new Mode(false, true);

    static String canonicalRequest(Wire w, String service, List<String> signed, Mode mode) {
        String target = w.target.replaceFirst("^[a-zA-Z]+://[^/?]*", ""); // absolute-form, as sent to a proxy
        int q = target.indexOf('?');
        String path = q < 0 ? target : target.substring(0, q);
        String query = q < 0 ? "" : target.substring(q + 1);
        if (service.equals("s3")) {
            path = mode.s3Reencoded ? encode(decode(path, false), true) : path;
        } else {
            Deque<String> out = new ArrayDeque<>();
            for (String s : path.split("/")) {
                if (s.equals("..")) {
                    out.pollLast();
                } else if (!s.isEmpty() && !s.equals(".")) {
                    out.add(s);
                }
            }
            boolean slash = path.matches(".*/\\.{0,2}") && !out.isEmpty();
            path = encode("/" + String.join("/", out) + (slash ? "/" : ""), true);
        }
        path = path.isEmpty() ? "/" : path;
        List<String> pairs = new ArrayList<>();
        for (String p : query.split("&")) {
            if (!p.isEmpty()) {
                String[] kv = p.split("=", 2);
                // \0 sorts name before value whatever follows
                pairs.add(encode(decode(kv[0], mode.plusIsSpace), false) + "\0"
                        + encode(decode(kv.length > 1 ? kv[1] : "", mode.plusIsSpace), false));
            }
        }
        Collections.sort(pairs);
        StringBuilder sb = new StringBuilder(w.method + "\n" + path + "\n" + String.join("&", pairs).replace('\0', '=') + "\n");
        for (String name : signed) {
            sb.append(name).append(':').append(String.join(",",
                    w.values(name).stream().map(v -> v.strip().replaceAll("\\s+", " ")).toList())).append('\n');
        }
        return sb.append('\n').append(String.join(";", signed)).append('\n').append(sha(w.body)).toString();
    }

    static String sha(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    static byte[] hmac(byte[] key, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.ISO_8859_1));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    static String signature(String canonical, String amzDate, String day, String region, String service) {
        return signature(SECRET, canonical, amzDate, day, region, service);
    }

    static String signature(String secret, String canonical, String amzDate, String day, String region, String service) {
        String scope = day + "/" + region + "/" + service + "/aws4_request";
        byte[] key = ("AWS4" + secret).getBytes(StandardCharsets.ISO_8859_1);
        for (String part : new String[]{day, region, service, "aws4_request"}) {
            key = hmac(key, part);
        }
        return HexFormat.of().formatHex(hmac(key, "AWS4-HMAC-SHA256\n" + amzDate + "\n" + scope + "\n"
                + sha(canonical.getBytes(StandardCharsets.ISO_8859_1))));
    }

    static boolean matches(Wire w, Mode mode) {
        Matcher m = AUTH.matcher(w.first("authorization"));
        assertTrue(m.matches());
        String canonical = canonicalRequest(w, m.group(4), List.of(m.group(5).split(";")), mode);
        return signature(canonical, w.first("x-amz-date"), m.group(2), m.group(3), m.group(4)).equals(m.group(6));
    }

    /** null when valid, else why not; {@code signedState} is the request as it was when signed, for the diff only. */
    static String verify(Wire w, Wire signedState, Mode mode) {
        List<String> auth = w.values("authorization");
        if (auth.size() != 1) {
            return auth.size() + " Authorization headers " + auth;
        }
        Matcher m = AUTH.matcher(auth.get(0).trim());
        if (!m.matches()) {
            return "not a SigV4 Authorization: " + auth.get(0);
        }
        List<String> signed = List.of(m.group(5).split(";"));
        for (String name : List.of("x-amz-date", "host")) {
            if (w.values(name).size() != 1) {
                return name + " sent " + w.values(name).size() + " times";
            }
        }
        String canonical = canonicalRequest(w, m.group(4), signed, mode);
        if (!matches(w, mode)) {
            String diff = "";
            if (signedState != null) {
                String[] a = canonicalRequest(signedState, m.group(4), signed, mode).split("\n", -1);
                String[] b = canonical.split("\n", -1);
                for (int i = 0; i < Math.min(a.length, b.length); i++) {
                    if (!a[i].equals(b[i])) {
                        diff += "\n  DIFF line " + i + " signed=[" + a[i] + "] wire=[" + b[i] + "]";
                    }
                }
                diff += "\n  signed-state canonical reproduces the signature: "
                        + matches(new Wire(signedState.method, signedState.target, signedState.headers, signedState.body), mode);
            }
            return "MISMATCH" + diff + "\n--- wire canonical\n" + canonical;
        }
        for (String[] h : w.headers) {
            String name = h[0].toLowerCase();
            if (name.startsWith("x-amz-") && !name.equals("x-amz-trace-id") && !signed.contains(name)) {
                return "UNSIGNED x-amz header " + name;
            }
        }
        String declared = w.first("x-amz-content-sha256");
        if (m.group(4).equals("s3") && !sha(w.body).equals(declared)) {
            return "x-amz-content-sha256 " + declared + " but body is " + sha(w.body);
        }
        return null;
    }

    static Wire read(InputStream in) throws IOException {
        List<String[]> headers = new ArrayList<>();
        String requestLine = line(in);
        if (requestLine == null || requestLine.isEmpty()) {
            return null;
        }
        for (String s = line(in); s != null && !s.isEmpty(); s = line(in)) {
            int colon = s.indexOf(':');
            headers.add(new String[]{s.substring(0, colon), s.substring(colon + 1)});
        }
        int a = requestLine.indexOf(' ');
        int b = requestLine.lastIndexOf(" HTTP/");
        Wire head = new Wire(requestLine.substring(0, a), requestLine.substring(a + 1, b), headers, null);
        byte[] body = new byte[0];
        if (head.first("content-length") != null) {
            body = in.readNBytes(Integer.parseInt(head.first("content-length").trim()));
        } else if (head.first("transfer-encoding") != null) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            for (int n = Integer.parseInt(line(in), 16); n > 0; n = Integer.parseInt(line(in), 16)) {
                out.write(in.readNBytes(n));
                line(in);
            }
            line(in);
            body = out.toByteArray();
        }
        return new Wire(head.method, head.target, headers, body);
    }

    static String line(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) != -1 && c != '\n') {
            sb.append((char) c);
        }
        if (c == -1 && sb.isEmpty()) {
            return null;
        }
        return sb.toString().replaceAll("\r$", "");
    }

    // ---------------------------------------------------------------- harness

    ServerSocket socket;
    String base;
    final List<Wire> received = Collections.synchronizedList(new ArrayList<>());
    final List<Wire> signedStates = Collections.synchronizedList(new ArrayList<>());
    int failFirst; // answers 503 to this many requests
    boolean perf;
    HttpClientFactory factory;
    Consumer<HttpRequest> onEnter = r -> {
    };
    Consumer<ScenarioRuntime> onStep = rt -> {
    };
    AwsSigV4AuthHandler handler; // signs every request in place of a configured auth
    SuiteResult result;

    @BeforeEach
    void start() throws IOException {
        socket = new ServerSocket(0, 50, InetAddress.getByName("localhost"));
        base = "http://localhost:" + socket.getLocalPort();
        Thread t = new Thread(() -> {
            while (!socket.isClosed()) {
                try (Socket s = socket.accept()) {
                    s.setSoTimeout(5000);
                    Wire w = read(s.getInputStream());
                    if (w == null) {
                        continue;
                    }
                    received.add(w);
                    String status = received.size() <= failFirst ? "503 Busy" : "200 OK";
                    String extra = "";
                    if (w.target.contains("/redirect")) {
                        status = "302 Found";
                        extra = "Location: " + base + "/items?hop=2\r\n";
                    } else if (w.target.contains("/login")) {
                        extra = "Set-Cookie: sid=abc123; Path=/\r\nSet-Cookie: theme=dark; Path=/\r\n";
                    }
                    s.getOutputStream().write(("HTTP/1.1 " + status + "\r\n" + extra + "Content-Type: application/json\r\n"
                            + "Content-Length: 11\r\nConnection: close\r\n\r\n{\"ok\":true}").getBytes(StandardCharsets.ISO_8859_1));
                    s.getOutputStream().flush();
                } catch (Exception e) {
                    if (!socket.isClosed()) {
                        e.printStackTrace();
                    }
                }
            }
        });
        t.setDaemon(true);
        t.start();
    }

    @AfterEach
    void stop() throws IOException {
        socket.close();
    }

    static Wire snapshot(HttpRequest r) {
        List<String[]> headers = new ArrayList<>();
        Map<String, List<String>> sent = r.getHeaders() == null ? Map.of() : r.getHeaders();
        sent.forEach((k, vs) -> new ArrayList<Object>(vs).forEach(v -> headers.add(new String[]{k, "" + v})));
        String target = r.getUrlAndPath().replaceFirst("^[a-zA-Z]+://[^/?]*", "").replaceFirst("#.*", "");
        return new Wire(r.getMethod(), target.startsWith("/") ? target : "/" + target, headers, r.getBody() == null ? new byte[0] : r.getBody());
    }

    void run(String service, String token, String steps) {
        StringBuilder sb = new StringBuilder("Feature: wire\n\nScenario: wire\n");
        if (handler == null) {
            sb.append("* configure auth = { type: 'aws', accessKey: 'AKIDEXAMPLE', secretKey: '").append(SECRET)
                    .append("', region: 'us-east-1', service: '").append(service).append("'")
                    .append(token == null ? "" : ", sessionToken: '" + token + "'").append(" }\n");
        }
        sb.append(steps.replace("BASE", base));
        Runner.Builder builder = Runner.builder()
                .features(Feature.read(Resource.text(sb.toString())))
                .outputHtmlReport(false).outputConsoleSummary(false).backupOutputDir(false).retainStepLogs(true)
                .listener(event -> {
                    if (event instanceof HttpRunEvent e && e.type() == RunEventType.HTTP_ENTER) {
                        signedStates.add(snapshot(e.request()));
                        onEnter.accept(e.request());
                    }
                    if (event instanceof StepRunEvent e && e.type() == RunEventType.STEP_ENTER) {
                        if (handler != null) {
                            e.scenarioRuntime().getHttp().auth(handler);
                        }
                        onStep.accept(e.scenarioRuntime());
                    }
                    return true;
                });
        if (factory != null) {
            builder.httpClientFactory(factory);
        }
        Suite suite = builder.buildSuite();
        if (perf) {
            PerfHook hook = new PerfHook() {
                @Override
                public String getPerfEventName(HttpRequest request, ScenarioRuntime runtime) {
                    return request.getMethod();
                }

                @Override
                public void reportPerfEvent(PerfEvent event) {
                }
            };
            try {
                java.lang.reflect.Method m = Suite.class.getDeclaredMethod("setPerfHook", PerfHook.class); // package-private
                m.setAccessible(true);
                m.invoke(suite, hook);
            } catch (ReflectiveOperationException e) {
                throw new RuntimeException(e);
            }
        }
        result = suite.run();
    }

    void check(int count, Mode mode) {
        assertFalse(result.isFailed(), () -> "FEATURE FAILED " + String.join("\n", result.getErrors()));
        assertEquals(count, received.size(), "requests received");
        StringBuilder failures = new StringBuilder();
        for (int i = 0; i < count; i++) {
            Wire signedState = signedStates.size() == count ? signedStates.get(i) : null;
            String failure = verify(received.get(i), signedState, mode);
            if (failure != null) {
                failures.append("\n#").append(i + 1).append(' ').append(received.get(i).target).append(": ").append(failure);
            }
        }
        assertTrue(failures.isEmpty(), failures.toString());
    }

    void signedOnTheWire(String service, int count, String steps) {
        run(service, null, steps);
        check(count, AS_SENT);
    }

    void signedOnTheWire(int count, String steps) {
        signedOnTheWire("execute-api", count, steps);
    }

    String wire(int i, String header) {
        return String.join("|", received.get(i).values(header).stream().map(String::strip).toList());
    }

    List<String> signedHeaders(int i) {
        Matcher m = AUTH.matcher(wire(i, "authorization"));
        assertTrue(m.matches(), wire(i, "authorization"));
        return List.of(m.group(5).split(";"));
    }

    // ---------------------------------------------------------------- the verifier itself

    @Test
    void c00_verifier_matches_aws_published_vectors() throws Exception {
        List<Path> reqs;
        try (Stream<Path> files = Files.walk(Path.of("src/test/resources/io/karatelabs/http/aws-sig-v4-test-suite"))) {
            reqs = files.filter(p -> p.toString().endsWith(".req")).sorted().toList();
        }
        int checked = 0;
        for (Path req : reqs) {
            String stem = req.toString().replaceAll("\\.req$", "");
            String text = Files.readString(req, StandardCharsets.ISO_8859_1).replace("\r\n", "\n");
            if (text.contains("\n ")) {
                continue; // obsolete line folding, which this server does not read
            }
            int blank = text.indexOf("\n\n");
            String head = blank < 0 ? text : text.substring(0, blank);
            String body = blank < 0 ? "" : text.substring(blank + 2);
            String[] lines = head.split("\n");
            List<String[]> headers = new ArrayList<>();
            for (int i = 1; i < lines.length; i++) {
                headers.add(lines[i].split(":", 2));
            }
            String creq = Files.readString(Path.of(stem + ".creq"), StandardCharsets.ISO_8859_1).replace("\r\n", "\n");
            Matcher token = Pattern.compile("(?m)^x-amz-security-token:(.*)$").matcher(creq);
            if (token.find() && headers.stream().noneMatch(h -> h[0].equalsIgnoreCase("x-amz-security-token"))) {
                headers.add(new String[]{"X-Amz-Security-Token", token.group(1)});
            }
            headers.add(new String[]{"Authorization", Files.readString(Path.of(stem + ".authz")).trim()});
            int end = lines[0].lastIndexOf(" HTTP/");
            int space = lines[0].indexOf(' ');
            Wire w = new Wire(lines[0].substring(0, space), lines[0].substring(space + 1, end), headers,
                    body.getBytes(StandardCharsets.ISO_8859_1));
            Matcher m = AUTH.matcher(w.first("authorization"));
            assertTrue(m.matches(), stem);
            assertEquals(creq, canonicalRequest(w, m.group(4), List.of(m.group(5).split(";")), AS_SENT), stem);
            assertTrue(matches(w, AS_SENT), stem);
            checked++;
        }
        assertTrue(checked > 25, "" + checked);
    }

    // ---------------------------------------------------------------- 1, 2

    @Test
    void c01_get_no_params() {
        signedOnTheWire(3, """
                * url 'BASE/items'
                * method get
                * url 'BASE'
                * method get
                * url 'BASE/'
                * method get
                """);
    }

    @Test
    void c02a_params_needing_encoding() {
        signedOnTheWire(1, """
                * url 'BASE/items'
                * param q = 'a b+c/d&e=f'
                * param uni = 'é東京'
                * param chars = "~!*'();:@$,?#[]%|"
                * param empty = ''
                * param tag = ['y', 'x', 'y']
                * param B = 1
                * param a = 2
                * param 'na me' = 'v'
                * method get
                """);
    }

    @Test
    void c02b_params_in_url_and_by_param() {
        signedOnTheWire(2, """
                * url 'BASE/items?id=9&enc=a%2Fb%20c&flag&blank='
                * param id = 1
                * param z = 'x y'
                * method get
                * url 'BASE/items?id=9&enc=a%2Fb%20c&flag&blank=&u=%C3%A9'
                * method get
                """);
    }

    @Test
    void c02c_raw_plus_in_url_query() {
        run("execute-api", null, """
                * url 'BASE/items?q=a+b'
                * method get
                * url 'BASE/items?q=a+b'
                * param z = 1
                * method get
                """);
        check(2, AS_SENT);
    }

    @Test
    void c02d_url_query_java_uri_rejects() {
        signedOnTheWire(1, """
                * url 'BASE/items?q=a|b&r={x}&s=a b'
                * method get
                """);
    }

    static final String REJECTED_URLS = """
            * url 'BASE/a|b/{c}/d e/é?q=a|b&r={x}&s=a b&u=é&enc=%2F'
            * method get
            * url 'BASE?q=a|b'
            * method get
            """;

    @Test
    void c02e_url_path_java_uri_rejects() {
        signedOnTheWire(2, REJECTED_URLS);
        assertEquals("/a|b/{c}/d%20e/%C3%A9?q=a|b&r={x}&s=a%20b&u=%C3%A9&enc=%2F", received.get(0).target);
    }

    @Test
    void c02f_url_path_java_uri_rejects_s3() {
        signedOnTheWire("s3", 2, REJECTED_URLS);
    }

    @Test
    void c02g_url_java_uri_rejects_signed_again_after_a_listener() {
        onEnter = r -> r.putHeader("X-New", "n");
        signedOnTheWire("s3", 2, REJECTED_URLS);
        assertEquals("n", wire(0, "x-new"));
    }

    @Test
    void c02d_control_same_url_without_auth() {
        run("execute-api", null, """
                * configure auth = null
                * url 'BASE/items?q=a|b&r={x}&s=a b'
                * method get
                """);
        assertFalse(result.isFailed(), () -> String.join("\n", result.getErrors()));
    }

    // ---------------------------------------------------------------- 3

    static final String PATHS = """
            * url 'BASE/a%20b/c%2Fd/é'
            * method get
            * url 'BASE/x/./y/../z'
            * method get
            * url 'BASE/x/y/'
            * method get
            * url 'BASE/x//y'
            * method get
            * url 'BASE'
            * path 'my item', 'a&b=c', '/'
            * method get
            * url 'BASE/x/..'
            * method get
            """;

    @Test
    void c03a_paths_other_service() {
        signedOnTheWire(6, PATHS);
    }

    @Test
    void c03b_paths_s3() {
        signedOnTheWire("s3", 6, PATHS);
    }

    @Test
    void c03c_leading_double_slash_s3() {
        run("s3", null, """
                * url 'BASE//bucket/key'
                * method get
                """);
        check(1, AS_SENT);
    }

    @Test
    @Disabled("an s3 path is signed as sent, not with its sub-delimiters encoded as S3 encodes a key")
    void c03d_s3_path_sub_delims_server_reencodes() {
        // S3's rule is UriEncode(key), every byte but the unreserved ones: what a server decoding the path computes
        run("s3", null, """
                * url 'BASE'
                * path 'bucket', "a+b@c:d$e,f(g)!'*.txt"
                * method get
                """);
        check(1, new Mode(true, true));
    }

    // ---------------------------------------------------------------- 4

    @Test
    void c04a_json_body() {
        signedOnTheWire(2, """
                * url 'BASE/items'
                * request { name: 'a/b', n: 1.50, list: [1, null, true], html: '<b>' }
                * method post
                * request [1, 2]
                * method put
                """);
    }

    @Test
    void c04b_string_body() {
        signedOnTheWire(2, """
                * url 'BASE/items'
                * request 'hello world'
                * method post
                * request ''
                * method post
                """);
    }

    @Test
    void c04c_xml_body_and_soap() {
        signedOnTheWire(3, """
                * url 'BASE/items'
                * request <a><b c="d">é</b></a>
                * method post
                * request <a/>
                * soap action 'urn:x'
                * configure headers = { 'X-One': '1' }
                * request <Envelope xmlns="http://www.w3.org/2003/05/soap-envelope"/>
                * soap action 'urn:x'
                """);
    }

    @Test
    void c04d_non_ascii_body() {
        signedOnTheWire(2, """
                * url 'BASE/items'
                * request { name: 'é東京😀' }
                * method post
                * request 'é東京😀'
                * method post
                """);
    }

    @Test
    void c04e_explicit_content_type() {
        signedOnTheWire(6, """
                * url 'BASE/items'
                * header Content-Type = 'application/json; charset=utf-8'
                * request { name: 'é' }
                * method post
                * header content-type = 'application/json;charset=ISO-8859-1'
                * request { name: 'é' }
                * method post
                * header Content-Type = 'application/vnd.api+json;  version=1'
                * request { name: 'é' }
                * method post
                * header Content-Type = ''
                * request 'x'
                * method post
                * header Content-Type = 'garbage'
                * request 'x'
                * method post
                * header Content-Type = 'application/json'
                * method get
                """);
    }

    @Test
    void c04f_configure_charset_non_utf8() {
        signedOnTheWire(2, """
                * url 'BASE/items'
                * configure charset = 'ISO-8859-1'
                * request { name: 'é' }
                * method post
                * header Content-Type = 'text/plain'
                * request 'é'
                * method post
                """);
    }

    @Test
    void c04g_configure_charset_null() {
        signedOnTheWire(3, """
                * url 'BASE/items'
                * configure charset = null
                * request { name: 'é' }
                * method post
                * header Content-Type = 'text/plain'
                * request 'é'
                * method post
                * header Content-Type = 'application/json; version=1'
                * request {}
                * method post
                """);
    }

    @Test
    void c04h_binary_body_s3_put_and_delete_no_body() {
        signedOnTheWire("s3", 3, """
                * url 'BASE/bucket/key'
                * def bytes = karate.toBytes([0, 1, 200, 255])
                * request bytes
                * method put
                * method delete
                * request ''
                * method put
                """);
    }

    // ---------------------------------------------------------------- 5, 6

    @Test
    void c05a_form_fields_post() {
        signedOnTheWire(1, """
                * url 'BASE/items'
                * form field a = 'x y+z&=é'
                * form field list = ['1', '2']
                * form field empty = ''
                * method post
                """);
    }

    @Test
    void c05b_form_fields_get() {
        signedOnTheWire(1, """
                * url 'BASE/items'
                * form field a = 'x y+z&=é'
                * form field b = 'c'
                * param p = 1
                * method get
                """);
    }

    @Test
    void c06a_multipart() {
        signedOnTheWire(2, """
                * url 'BASE/items'
                * multipart field msg = 'hé llo'
                * multipart field js = { a: 1 }
                * multipart file f = { value: 'file é', filename: 'é.txt', contentType: 'text/plain' }
                * method post
                * header Content-Type = 'multipart/form-data; boundary=abc'
                * multipart field msg = 'x'
                * method post
                """);
    }

    // ---------------------------------------------------------------- 7

    @Test
    void c07a_custom_headers() {
        signedOnTheWire(1, """
                * url 'BASE/items'
                * header X-MiXeD-Case = 'v'
                * header X-Repeat = ['b', 'a  c', 'b']
                * header X-Spaces = '  lead  inner   trail  '
                * header X-Empty = ''
                * header x-amz-meta-foo = 'bar'
                * header X-Quoted = '"a   b"'
                * method get
                """);
    }

    @Test
    void c07b_configure_headers_map() {
        signedOnTheWire(2, """
                * url 'BASE/items'
                * configure headers = { 'X-One': '1', 'x-two': ['2', '3'] }
                * method get
                * header X-ONE = 'step'
                * request {}
                * method post
                """);
    }

    @Test
    void c07c_configure_headers_function() {
        signedOnTheWire(5, """
                * url 'BASE/items'
                * configure headers = function(request){ return { 'X-Url': request.url, 'X-Method': request.method } }
                * method get
                * param q = 'a b'
                * request { a: 1 }
                * method post
                * form field a = 'b'
                * method get
                * form field a = 'b'
                * method post
                * multipart field a = 'b'
                * method post
                """);
    }

    @Test
    void c07d_cookies_configured_and_step() {
        signedOnTheWire(1, """
                * url 'BASE/items'
                * configure cookies = { one: '1', two: 'a b' }
                * cookie three = 'x=y;z'
                * method get
                """);
        assertTrue(wire(0, "authorization").contains("SignedHeaders=cookie;"));
    }

    @Test
    void c07e_cookie_jar() {
        signedOnTheWire(2, """
                * url 'BASE/login'
                * method get
                * url 'BASE/items'
                * method get
                """);
        assertEquals(1, received.get(1).values("cookie").size());
        assertTrue(wire(1, "authorization").contains("SignedHeaders=cookie;"));
    }

    @Test
    void c07e2_cookie_set_over_a_stored_one_is_sent_and_signed_alone() {
        failFirst = 1;
        signedOnTheWire(4, """
                * url 'BASE/login'
                * configure cookies = { theme: 'light' }
                * configure retry = { count: 2, interval: 0 }
                * retry until responseStatus == 200
                * method get
                * url 'BASE/items'
                * cookie sid = 'mine'
                * method get
                * def r = karate.http('BASE/items').cookie('sid', 'mine').get()
                """);
        for (int i = 2; i < 4; i++) {
            assertEquals(1, received.get(i).values("cookie").size());
            assertEquals(List.of("sid=mine", "theme=dark"), Stream.of(wire(i, "cookie").split("; ")).sorted().toList());
            assertTrue(signedHeaders(i).contains("cookie"), wire(i, "authorization"));
        }
    }

    @Test
    void c07f_cookie_from_shared_apache_store() {
        org.apache.hc.client5.http.cookie.BasicCookieStore store = new org.apache.hc.client5.http.cookie.BasicCookieStore();
        factory = () -> new ApacheHttpClient(store);
        run("execute-api", null, """
                * url 'BASE/login'
                * method get
                * url 'BASE/items'
                * method get
                """);
        check(2, AS_SENT);
    }

    @Test
    void c07h_user_sets_transport_headers() {
        signedOnTheWire(2, """
                * url 'BASE/items'
                * header Accept-Encoding = 'identity'
                * header User-Agent = 'me'
                * header Connection = 'close'
                * header Host = 'other.test'
                * header X-Amz-Date = '20200101T000000Z'
                * header Authorization = 'stale'
                * method get
                * method get
                """);
    }

    // ---------------------------------------------------------------- 8, 9

    @Test
    void c08_session_token() {
        run("s3", "FwoGZX/session+token==", """
                * url 'BASE/items'
                * method get
                * request { a: 1 }
                * method post
                """);
        check(2, AS_SENT);
        assertEquals("FwoGZX/session+token==", wire(0, "x-amz-security-token"));
    }

    @Test
    void c09a_explicit_port_and_upper_case_host() {
        signedOnTheWire(1, "* url 'BASE/items'\n* method get\n".replace("BASE", base.replace("localhost", "LOCALHOST")));
    }

    @Test
    void c09b_explicit_default_port_through_proxy() {
        signedOnTheWire(3, """
                * configure proxy = 'BASE'
                * url 'http://api.example.test:80/items'
                * method get
                * url 'http://API.Example.test/items'
                * param a = 1
                * method get
                * url 'HTTP://api.example.test/items'
                * method get
                """);
    }

    static final String API_HOST = "abc123.execute-api.us-east-1.amazonaws.com";

    @Test
    void c09e_host_the_user_set_is_signed_and_sent() {
        signedOnTheWire(5, """
                * url 'BASE/items'
                * header Host = 'API_HOST'
                * method get
                * method get
                * configure headers = { host: 'API_HOST' }
                * request { a: 1 }
                * method post
                * configure headers = function(request){ return { Host: 'API_HOST', 'X-Url': request.url } }
                * method get
                * configure headers = null
                * def r = karate.http('BASE/items').header('Host', 'API_HOST').get()
                """.replace("API_HOST", API_HOST));
        assertEquals(List.of(API_HOST, base.substring(7), API_HOST, API_HOST, API_HOST),
                List.of(wire(0, "host"), wire(1, "host"), wire(2, "host"), wire(3, "host"), wire(4, "host")));
    }

    @Test
    void c09f_host_the_user_set_is_signed_and_sent_on_every_retry_attempt() {
        failFirst = 2;
        signedOnTheWire(3, RETRY.replace("* param", "* header Host = '" + API_HOST + "'\n* param"));
        assertEquals(List.of(API_HOST, API_HOST, API_HOST), List.of(wire(0, "host"), wire(1, "host"), wire(2, "host")));
    }

    @Test
    void c09g_host_follows_a_url_a_listener_changed_unless_the_user_set_it() {
        String upper = base.replace("localhost", "LOCALHOST");
        onEnter = r -> r.setUrl(upper + "/other?a=1");
        signedOnTheWire(2, """
                * url 'BASE/items'
                * method get
                * header Host = 'API_HOST'
                * method get
                """.replace("API_HOST", API_HOST));
        assertEquals(List.of("/other?a=1", "/other?a=1"), List.of(received.get(0).target, received.get(1).target));
        assertEquals(List.of(upper.substring(7), API_HOST), List.of(wire(0, "host"), wire(1, "host")));
    }

    @Test
    void c09h_host_of_a_handler_set_before_a_headers_function_follows_the_url_unless_the_user_set_it() {
        String upper = base.replace("localhost", "LOCALHOST");
        handler = new Counting();
        // the function is handed a request the handler has signed for the first URL, and moves the builder to the second
        onStep = rt -> rt.setVariable("moveTo", (JavaInvokable) args -> rt.getHttp().url(args[0] + ""));
        run(null, null, """
                * configure headers = function(request){ moveTo('UPPER/moved'); return { 'X-Url': request.url } }
                * url 'BASE/items'
                * method get
                * url 'BASE/items'
                * header Host = 'API_HOST'
                * method get
                """.replace("API_HOST", API_HOST).replace("UPPER", upper));
        check(2, AS_SENT);
        assertEquals(List.of("/moved", "/moved"), List.of(received.get(0).target, received.get(1).target));
        assertEquals(List.of(base + "/items", base + "/items"), List.of(wire(0, "x-url"), wire(1, "x-url")));
        assertEquals(List.of(upper.substring(7), API_HOST), List.of(wire(0, "host"), wire(1, "host")));
    }

    @Test
    void c09i_host_a_listener_set_is_the_users_even_when_it_is_what_the_handler_derived() {
        String upper = base.replace("localhost", "LOCALHOST");
        onEnter = r -> {
            r.putHeader("Host", base.substring(7));
            r.setUrl(upper + "/other?a=1");
        };
        signedOnTheWire(1, """
                * url 'BASE/items'
                * method get
                """);
        assertEquals("/other?a=1", received.get(0).target);
        assertEquals(base.substring(7), wire(0, "host"));
    }

    @Test
    void c09j_host_set_on_a_builder_after_a_build_is_the_users_even_when_it_is_what_the_handler_derived() {
        String upper = base.replace("localhost", "LOCALHOST");
        HttpRequestBuilder b = new HttpRequestBuilder(null).url(base + "/items").method("get").auth(new AwsSigV4AuthHandler(config()));
        assertEquals(base.substring(7), b.build().getHeader("Host"));
        assertEquals(upper.substring(7), b.url(upper + "/items").build().getHeader("Host"));

        b.header("host", upper.substring(7)); // the value the handler wrote, now the caller's
        HttpRequest kept = b.url(base + "/items").build();
        assertEquals(upper.substring(7), kept.getHeader("Host"));
        assertTrue(kept.getHeader("Authorization").contains("SignedHeaders=host;"));

        b.removeHeader("HOST");
        assertEquals(base.substring(7), b.build().getHeader("Host"));
        assertEquals(upper.substring(7), b.url(upper + "/items").build().getHeader("Host"));
    }

    @Test
    void c09k_host_follows_the_url_once_a_listener_says_the_url_decides_and_is_signed_as_sent() {
        onEnter = r -> r.setHostFromUri(true);
        signedOnTheWire(1, """
                * url 'BASE/items'
                * header Host = 'API_HOST'
                * method get
                """.replace("API_HOST", API_HOST));
        assertEquals(base.substring(7), wire(0, "host"));
    }

    @Test
    void c09c_underscore_host_through_proxy() {
        run("s3", null, """
                * configure proxy = 'BASE'
                * url 'http://my_bucket.example.test/items'
                * method get
                """);
        check(1, AS_SENT);
        assertEquals("my_bucket.example.test", wire(0, "host"));
    }

    @Test
    void c09c_underscore_host_with_port_signed_again_after_a_listener() {
        onEnter = r -> r.putHeader("X-New", "n");
        run("s3", null, """
                * configure proxy = 'BASE'
                * url 'http://my_bucket.example.test:8080/items'
                * method get
                """);
        check(1, AS_SENT);
        assertEquals("my_bucket.example.test:8080", wire(0, "host"));
    }

    @Test
    void c09c_control_underscore_host_without_auth() {
        run("s3", null, """
                * configure auth = null
                * configure proxy = 'BASE'
                * url 'http://my_bucket.example.test/items'
                * method get
                """);
        assertEquals("my_bucket.example.test", wire(0, "host"));
    }

    @Test
    void c09d_fragment_and_query_without_path() {
        signedOnTheWire(2, """
                * url 'BASE/items#frag'
                * method get
                * url 'BASE?a=b'
                * method get
                """);
    }

    // ---------------------------------------------------------------- 10, 11, 12

    static final String RETRY = """
            * url 'BASE/items'
            * configure retry = { count: 3, interval: 1100 }
            * configure headers = function(r){ return { 'X-H': 'v' } }
            * configure cookies = { c: '1' }
            * param q = 'a b'
            * request { a: 1 }
            * retry until responseStatus == 200
            * method post
            """;

    @Test
    void c10a_retry_three_attempts() {
        failFirst = 2;
        signedOnTheWire(3, RETRY);
        assertEquals(3, received.stream().map(w -> w.first("x-amz-date")).distinct().count());
    }

    @Test
    void c10b_retry_form_and_multipart() {
        failFirst = 2;
        signedOnTheWire(4, """
                * url 'BASE/items'
                * configure retry = { count: 3, interval: 0 }
                * form field a = 'b c'
                * retry until responseStatus == 200
                * method get
                * multipart field a = 'b c'
                * retry until responseStatus == 200
                * method post
                """);
    }

    @Test
    void c11a_perf_mode() {
        perf = true;
        signedOnTheWire(4, """
                * url 'BASE/items'
                * param q = 'a b'
                * method get
                * request { a: 1 }
                * method post
                * form field a = 'b'
                * method get
                * multipart field a = 'b'
                * method post
                """);
    }

    @Test
    void c11b_perf_mode_with_retry() {
        perf = true;
        failFirst = 2;
        signedOnTheWire(3, RETRY);
    }

    @Test
    void c12_redirect_returned_not_followed() {
        signedOnTheWire(1, """
                * url 'BASE/redirect'
                * method get
                * status 302
                * match responseHeaders.Location[0] contains '/items?hop=2'
                """);
    }

    // ---------------------------------------------------------------- 13: an HTTP_ENTER listener changes the request

    static final String LISTENED = """
            * url 'BASE/items?u=1'
            * header X-Sig = 'before'
            * headers { 'X-List': ['a', 'b'] }
            * param q = 'a b'
            * request { a: 1 }
            * method post
            """;

    void listened(String service, Consumer<HttpRequest> onEnter) {
        this.onEnter = onEnter;
        run(service, null, LISTENED);
        check(1, AS_SENT);
    }

    @Test
    void c13a_listener_reads() {
        listened("execute-api", r -> {
            r.getHeaders().size();
            r.getParams().size();
            r.getBodyConverted();
            r.getUrlAndPath();
        });
        assertEquals(signedStates.get(0).first("authorization"), wire(0, "authorization"));
    }

    @Test
    void c13b_listener_adds_header() {
        listened("execute-api", r -> r.putHeader("X-New", "n"));
        assertEquals("n", wire(0, "x-new"));
        assertTrue(signedHeaders(0).contains("x-new"), wire(0, "authorization"));
    }

    @Test
    void c13b2_listener_adds_x_amz_header() {
        listened("s3", r -> r.putHeader("x-amz-meta-l", "n"));
        assertEquals("n", wire(0, "x-amz-meta-l"));
    }

    @Test
    void c13c_listener_replaces_signed_header() {
        listened("execute-api", r -> r.putHeader("X-Sig", "after"));
        assertEquals("after", wire(0, "x-sig"));
    }

    @Test
    void c13c2_listener_changes_a_header_value_list_in_place() {
        listened("execute-api", r -> r.getHeaders().get("X-List").set(1, "c"));
        assertEquals("a|c", wire(0, "x-list"));
    }

    @Test
    void c13c3_listener_removes_signed_header() {
        listened("execute-api", r -> r.removeHeader("X-Sig"));
        assertEquals("", wire(0, "x-sig"));
        assertFalse(signedHeaders(0).contains("x-sig"), wire(0, "authorization"));
    }

    @Test
    void c13c4_listener_puts_a_second_spelling_of_a_signing_header() {
        listened("execute-api", r -> r.getHeaders().put("x-amz-date", List.of("20200101T000000Z")));
        assertNotEquals("20200101T000000Z", wire(0, "x-amz-date"));
    }

    @Test
    void c13d_listener_changes_param() {
        listened("execute-api", r -> r.getParams().put("q", List.of("changed")));
        assertEquals("/items?u=1&q=changed", received.get(0).target);
    }

    @Test
    void c13d2_listener_changes_url() {
        listened("execute-api", r -> r.setUrl(base + "/other/item?x=1"));
        assertEquals("/other/item?x=1", received.get(0).target);
    }

    @Test
    void c13d3_listener_changes_method() {
        listened("execute-api", r -> r.setMethod("PUT"));
        assertEquals("PUT", received.get(0).method);
    }

    @Test
    void c13e_listener_replaces_body() {
        listened("execute-api", r -> r.setBody("{\"b\":2}".getBytes()));
        assertEquals("{\"b\":2}", new String(received.get(0).body), "listener body sent");
    }

    @Test
    void c13e2_listener_changes_the_body_bytes_in_place() {
        listened("execute-api", r -> r.getBody()[2] = 'b');
        assertEquals("{\"b\":1}", new String(received.get(0).body));
    }

    @Test
    void c13e3_listener_replaces_body_s3_with_session_token() {
        onEnter = r -> r.setBody("{\"b\":2}".getBytes());
        run("s3", "FwoGZX/session+token==", LISTENED);
        check(1, AS_SENT);
        assertEquals(sha("{\"b\":2}".getBytes()), wire(0, "x-amz-content-sha256"));
        assertEquals("FwoGZX/session+token==", wire(0, "x-amz-security-token"));
    }

    @Test
    void c13f_listener_sets_authorization() {
        onEnter = r -> r.putHeader("Authorization", "Custom abc");
        run("execute-api", null, LISTENED);
        assertFalse(result.isFailed(), () -> String.join("\n", result.getErrors()));
        assertEquals("Custom abc", wire(0, "authorization"), "sent as set, once");
    }

    @Test
    void c13f2_listener_sets_authorization_and_changes_the_rest() {
        onEnter = r -> {
            r.putHeader("X-Sig", "after");
            r.getParams().put("q", List.of("changed"));
            r.setBody("{\"b\":2}".getBytes());
            r.putHeader("Authorization", "Custom abc");
        };
        run("execute-api", null, LISTENED);
        assertFalse(result.isFailed(), () -> String.join("\n", result.getErrors()));
        assertEquals("Custom abc", wire(0, "authorization"), "sent as set, once");
        assertEquals("after", wire(0, "x-sig"));
        assertEquals("/items?u=1&q=changed", received.get(0).target);
        assertEquals("{\"b\":2}", new String(received.get(0).body));
    }

    @Test
    void c13f3_listener_removes_authorization() {
        onEnter = r -> r.removeHeader("Authorization");
        run("execute-api", null, LISTENED);
        assertFalse(result.isFailed(), () -> String.join("\n", result.getErrors()));
        assertEquals(List.of(), received.get(0).values("authorization"));
    }

    @Test
    void c13f4_listener_sets_headers_that_cannot_be_changed() {
        listened("execute-api", r -> {
            r.setHeaders(Map.copyOf(r.getHeaders()));
            r.getParams().put("q", List.of("changed"));
        });
        assertEquals("/items?u=1&q=changed", received.get(0).target);
    }

    @Test
    void c13g_listener_changes_every_retry_attempt() {
        failFirst = 2;
        onEnter = r -> r.getParams().put("attempt", List.of("" + signedStates.size()));
        run("execute-api", null, """
                * url 'BASE/items'
                * configure retry = { count: 3, interval: 0 }
                * request { a: 1 }
                * retry until responseStatus == 200
                * method post
                """);
        check(3, AS_SENT);
        assertEquals(List.of("/items?attempt=1", "/items?attempt=2", "/items?attempt=3"), received.stream().map(Wire::target).toList());
    }

    @Test
    void c13h_listener_changes_param_perf_mode() {
        perf = true;
        listened("execute-api", r -> r.getParams().put("q", List.of("changed")));
        assertEquals("/items?u=1&q=changed", received.get(0).target);
    }

    // ---------------------------------------------------------------- a request no listener changed is signed once

    static class Counting extends AwsSigV4AuthHandler {

        int applied;
        int signed;

        Counting() {
            super(config());
        }

        @Override
        public void apply(HttpRequestBuilder builder) {
            applied++;
            super.apply(builder);
        }

        @Override
        Signed sign(String method, String rawPath, String rawQuery, Map<String, List<String>> headers, byte[] payload) {
            signed++;
            return super.sign(method, rawPath, rawQuery, headers, payload);
        }

    }

    void counted(int requests, int signed, String steps) {
        Counting counting = new Counting();
        handler = counting;
        run(null, null, steps);
        check(requests, AS_SENT);
        assertEquals(requests, counting.applied, "builds");
        assertEquals(signed, counting.signed, "signatures");
    }

    static final String TWO_CALLS = """
            * url 'BASE/items'
            * param q = 'a b'
            * method get
            * request { a: 1 }
            * method post
            """;

    @Test
    void c15a_untouched_request_is_built_and_signed_once() {
        counted(2, 2, TWO_CALLS);
    }

    @Test
    void c15b_untouched_request_is_built_and_signed_once_per_retry_attempt() {
        failFirst = 2;
        counted(3, 3, """
                * url 'BASE/items'
                * configure retry = { count: 3, interval: 0 }
                * param q = 'a b'
                * request { a: 1 }
                * retry until responseStatus == 200
                * method post
                """);
    }

    @Test
    void c15c_untouched_request_is_built_and_signed_once_perf_mode() {
        perf = true;
        counted(2, 2, TWO_CALLS);
    }

    @Test
    void c15d_changed_request_is_built_once_and_signed_twice() {
        onEnter = r -> r.putHeader("X-New", "n");
        counted(2, 4, TWO_CALLS);
    }

    // ---------------------------------------------------------------- 14

    static Map<String, Object> config() {
        Map<String, Object> config = new HashMap<>(Map.of("accessKey", "AKIDEXAMPLE", "secretKey", SECRET,
                "region", "us-east-1", "service", "execute-api"));
        config.put("sessionToken", "SESSIONTOKEN");
        return config;
    }

    void curl(Object body) throws Exception {
        curl(b -> b.body(body));
    }

    String curl(Consumer<HttpRequestBuilder> with) throws Exception {
        HttpRequestBuilder b = new HttpRequestBuilder(null).url(base + "/items").method("post").param("q", "a b")
                .auth(new AwsSigV4AuthHandler(config()));
        with.accept(b);
        String curl = b.toCurlCommand();
        assertFalse(curl.contains(SECRET));
        Process p = new ProcessBuilder("sh", "-c", curl.replaceFirst("^curl", "curl -s")).redirectErrorStream(true).start();
        p.getInputStream().readAllBytes();
        assertEquals(0, p.waitFor());
        String failure = verify(received.get(0), null, AS_SENT);
        assertNull(failure, () -> failure + "\nbody " + new String(received.get(0).body));
        return curl;
    }

    @Test
    void c14a_curl_export_runs() throws Exception {
        curl(new java.util.LinkedHashMap<>(Map.of("a", 1)));
    }

    @Test
    void c14b_curl_export_runs_json_with_slash() throws Exception {
        curl(new java.util.LinkedHashMap<>(Map.of("a", "x/y")));
    }

    @Test
    void c14b_curl_export_runs_xml() throws Exception {
        curl(io.karatelabs.common.Xml.toXmlDoc("<a>x/y</a>"));
        assertTrue(new String(received.get(0).body).contains("<a>x/y</a>"));
    }

    @Test
    void c14b_curl_export_runs_form() throws Exception {
        curl(b -> b.formField("a", "x y*~/é").formField("b", "2"));
    }

    @Test
    void c14b_curl_export_runs_params_and_no_body() throws Exception {
        String curl = curl(b -> {
        });
        assertEquals(0, received.get(0).body.length);
        assertFalse(curl.contains("'Host:"), curl);
        assertEquals(base.substring(7), wire(0, "host"));
    }

    @Test
    void c14b_curl_export_runs_with_a_host_the_user_set() throws Exception {
        String curl = curl(b -> b.header("host", API_HOST).body(new java.util.LinkedHashMap<>(Map.of("a", 1))));
        assertTrue(curl.contains("-H 'host: " + API_HOST + "'"), curl);
        assertEquals(API_HOST, wire(0, "host"));
        assertTrue(signedHeaders(0).contains("host"));
    }

    @Test
    void c14b_curl_export_leaves_out_a_host_the_handler_derived_or_one_no_signature_covers() {
        HttpRequestBuilder b = new HttpRequestBuilder(null).url(base + "/items").method("get").auth(new AwsSigV4AuthHandler(config()));
        b.toCurlCommand();
        assertFalse(b.toCurlCommand().contains("'Host:")); // the first export left the derived Host on the builder
        b.header("Host", API_HOST);
        assertFalse(b.toCurlCommandPreview().contains(API_HOST));
        assertFalse(b.copy().hostFromUri(true).toCurlCommand().contains(API_HOST));
        assertFalse(new HttpRequestBuilder(null).url(base + "/items").method("get").header("Host", API_HOST)
                .auth(new BasicAuthHandler("u", "p")).toCurlCommand().contains(API_HOST));
        assertTrue(b.toCurlCommand().contains("-H 'Host: " + API_HOST + "'"));
    }

    @Test
    void c14c_curl_preview_does_not_sign() {
        String curl = new HttpRequestBuilder(null).url(base + "/items").method("get")
                .auth(new AwsSigV4AuthHandler(config())).toCurlCommandPreview();
        assertFalse(curl.contains(SECRET));
        assertFalse(curl.contains("SESSIONTOKEN"), curl);
        assertFalse(curl.matches("(?s).*[0-9a-f]{64}.*"), curl);
        assertTrue(curl.contains("Signature=<your-aws-signature>"), curl);
    }

    String log() {
        StringBuilder sb = new StringBuilder();
        result.getFeatureResults().get(0).getScenarioResults().get(0).getStepResults().forEach(s -> sb.append(s.getLog()));
        return sb.toString();
    }

    @Test
    void c14d_step_log_masks_secret_and_authorization() {
        run("s3", "SESSIONTOKEN", "* url 'BASE/items'\n* method get\n");
        check(1, AS_SENT);
        assertTrue(log().contains("X-Amz-Date"), log());
        assertFalse(log().contains(SECRET), log());
        assertFalse(log().contains("Signature="), log());
    }

    @Test
    void c14e_step_log_masks_session_token() {
        run("s3", "SESSIONTOKEN", "* url 'BASE/items'\n* method get\n");
        check(1, AS_SENT);
        assertEquals("SESSIONTOKEN", wire(0, "x-amz-security-token"));
        assertTrue(log().contains("X-Amz-Security-Token"), log());
        assertFalse(log().contains("SESSIONTOKEN"), log());
    }

    @Test
    void c14f_curl_preview_of_a_built_request_leaves_it_signed() throws Exception {
        try (HttpClient client = new ApacheHttpClient()) {
            HttpRequestBuilder b = new HttpRequestBuilder(client).url(base + "/items").method("post").param("q", "a b")
                    .body("{\"a\":1}").auth(new AwsSigV4AuthHandler(config()));
            HttpRequest request = b.build();
            assertTrue(b.toCurlCommandPreview().contains("Signature=<your-aws-signature>"));
            b.send(request);
        }
        String failure = verify(received.get(0), null, AS_SENT);
        assertNull(failure, failure);
    }

    @Test
    void q1_karate_http_lane_uses_configure_auth() {
        signedOnTheWire(1, "* def r = karate.http('BASE/items').get()\n");
    }

    @Test
    void q1b_karate_http_lane_signs_configured_headers_and_cookies() {
        signedOnTheWire(4, """
                * url 'BASE/login'
                * method get
                * configure cookies = { one: '1', two: 'a b' }
                * configure headers = { 'X-One': '1', 'x-two': ['2', '3'] }
                * def r = karate.http('BASE/items').param('q', 'a b').header('X-Script', 's').get()
                * configure headers = function(request){ return { 'X-Url': request.url, 'X-Method': request.method } }
                * def r = karate.http('BASE/items').post({ a: 1 })
                * def r = karate.http('BASE/items').formField('a', 'b c').post()
                """);
        assertTrue(signedHeaders(1).containsAll(List.of("cookie", "x-one", "x-two", "x-script")), wire(1, "authorization"));
        assertTrue(wire(1, "cookie").contains("sid=abc123") && wire(1, "cookie").contains("one=1"), wire(1, "cookie"));
        assertTrue(signedHeaders(2).containsAll(List.of("cookie", "x-url", "x-method", "content-type")), wire(2, "authorization"));
        assertEquals("POST", wire(2, "x-method"));
        assertTrue(signedHeaders(3).contains("x-url"), wire(3, "authorization"));
    }

    @Test
    void q1c_karate_http_lane_auth_null_sends_no_authorization() {
        run("execute-api", null, """
                * configure headers = { 'X-One': '1' }
                * def r = karate.http('BASE/items').auth(null).get()
                """);
        assertFalse(result.isFailed(), () -> String.join("\n", result.getErrors()));
        assertEquals(1, received.size());
        assertEquals(List.of(), received.get(0).values("authorization"));
        assertEquals(List.of(), received.get(0).values("x-amz-date"));
        assertEquals("1", wire(0, "x-one"));
    }

    @Test
    void q1d_karate_http_lane_auth_map_signs_with_its_own_key() {
        String other = "OTHERrXUtnFEMI/K7MDENG+bPxRfiCYOTHERKEY";
        run("execute-api", null, """
                * configure headers = { 'X-One': '1' }
                * def other = { type: 'aws', accessKey: 'AKIDOTHER', secretKey: '%s', region: 'eu-west-1', service: 's3' }
                * def r = karate.http('BASE/items').auth(other).put({ a: 1 })
                """.formatted(other));
        assertFalse(result.isFailed(), () -> String.join("\n", result.getErrors()));
        assertEquals(1, received.size());
        Wire w = received.get(0);
        assertEquals(1, w.values("authorization").size());
        Matcher m = AUTH.matcher(w.first("authorization"));
        assertTrue(m.matches(), w.first("authorization"));
        assertEquals(List.of("AKIDOTHER", "eu-west-1", "s3"), List.of(m.group(1), m.group(3), m.group(4)));
        List<String> signed = List.of(m.group(5).split(";"));
        assertTrue(signed.contains("x-one"), w.first("authorization"));
        assertEquals(signature(other, canonicalRequest(w, "s3", signed, AS_SENT), w.first("x-amz-date"), m.group(2), "eu-west-1", "s3"),
                m.group(6));
    }

    @Test
    void q1e_karate_http_lane_authorization_header_is_sent_as_set() {
        run("execute-api", null, "* def r = karate.http('BASE/items').header('Authorization', 'Custom abc').get()\n");
        assertFalse(result.isFailed(), () -> String.join("\n", result.getErrors()));
        assertEquals(1, received.size());
        assertEquals("Custom abc", wire(0, "authorization"), "sent as set, once");
        assertEquals(List.of(), received.get(0).values("x-amz-date"));
    }

    @Test
    void q4_repeated_apply_is_idempotent() {
        AwsSigV4AuthHandler handler = new AwsSigV4AuthHandler(config(), Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
        HttpRequestBuilder b = new HttpRequestBuilder(null).url(base).method("post").param("a", "1").body("x").auth(handler);
        String first = new java.util.TreeMap<>(b.build().getHeaders()).toString();
        assertEquals(first, new java.util.TreeMap<>(b.build().getHeaders()).toString());
    }

}
