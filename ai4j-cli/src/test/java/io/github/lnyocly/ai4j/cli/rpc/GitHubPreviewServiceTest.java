package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class GitHubPreviewServiceTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private StubHttpServer stubServer;

    @After
    public void tearDown() throws Exception {
        if (stubServer != null) {
            stubServer.close();
            stubServer = null;
        }
    }

    @Test
    public void testParseGitHubRemoteUrls() {
        GitHubPreviewService.RepoRef httpsGit = GitHubPreviewService.parseGitHubRemoteUrl("https://github.com/LnYo-Cly/ai4j.git");
        assertNotNull(httpsGit);
        assertEquals("LnYo-Cly", httpsGit.owner);
        assertEquals("ai4j", httpsGit.repo);

        GitHubPreviewService.RepoRef httpsPlain = GitHubPreviewService.parseGitHubRemoteUrl("https://github.com/LnYo-Cly/ai4j/");
        assertNotNull(httpsPlain);
        assertEquals("LnYo-Cly", httpsPlain.owner);
        assertEquals("ai4j", httpsPlain.repo);

        GitHubPreviewService.RepoRef sshScp = GitHubPreviewService.parseGitHubRemoteUrl("git@github.com:LnYo-Cly/ai4j-sdk.git");
        assertNotNull(sshScp);
        assertEquals("LnYo-Cly", sshScp.owner);
        assertEquals("ai4j-sdk", sshScp.repo);

        GitHubPreviewService.RepoRef sshUrl = GitHubPreviewService.parseGitHubRemoteUrl("ssh://git@github.com/octocat/hello.world.git");
        assertNotNull(sshUrl);
        assertEquals("octocat", sshUrl.owner);
        assertEquals("hello.world", sshUrl.repo);

        assertNull(GitHubPreviewService.parseGitHubRemoteUrl("https://gitlab.com/org/repo.git"));
        assertNull(GitHubPreviewService.parseGitHubRemoteUrl("git@bitbucket.org:org/repo.git"));
        assertNull(GitHubPreviewService.parseGitHubRemoteUrl(""));
    }

    @Test
    public void testDetectWorkspaceGitHubRepoStandardAndWorktree() throws Exception {
        Path mainRepo = tempFolder.newFolder("main-repo").toPath();
        Path dotGit = mainRepo.resolve(".git");
        Files.createDirectories(dotGit);
        String config = "[core]\n\trepositoryformatversion = 0\n"
                + "[remote \"upstream\"]\n\turl = https://github.com/upstream-org/upstream-repo.git\n"
                + "[remote \"origin\"]\n\turl = git@github.com:LnYo-Cly/ai4j.git\n";
        Files.write(dotGit.resolve("config"), config.getBytes(StandardCharsets.UTF_8));

        Path nestedDir = mainRepo.resolve("ai4j-desktop").resolve("src");
        Files.createDirectories(nestedDir);

        GitHubPreviewService service = new GitHubPreviewService(Collections.<String, String>emptyMap());
        Map<String, Object> ctx = service.resolveWorkspaceContext(nestedDir);
        assertEquals(Boolean.TRUE, ctx.get("found"));
        assertEquals("LnYo-Cly", ctx.get("owner"));
        assertEquals("ai4j", ctx.get("repo"));
        assertEquals("LnYo-Cly/ai4j", ctx.get("fullName"));

        // Linked git worktree (.git file -> gitdir -> commondir -> main .git/config)
        Path worktreeMeta = dotGit.resolve("worktrees").resolve("task-1");
        Files.createDirectories(worktreeMeta);
        Files.write(worktreeMeta.resolve("commondir"), "../..\n".getBytes(StandardCharsets.UTF_8));
        Path worktreeDir = tempFolder.newFolder("wt-1").toPath();
        Files.write(worktreeDir.resolve(".git"), ("gitdir: " + worktreeMeta.toAbsolutePath() + "\n").getBytes(StandardCharsets.UTF_8));

        Map<String, Object> wtCtx = service.resolveWorkspaceContext(worktreeDir);
        assertEquals(Boolean.TRUE, wtCtx.get("found"));
        assertEquals("LnYo-Cly/ai4j", wtCtx.get("fullName"));

        // Non-git directory
        Path plainDir = tempFolder.newFolder("plain-dir").toPath();
        Map<String, Object> plainCtx = service.resolveWorkspaceContext(plainDir);
        assertEquals(Boolean.FALSE, plainCtx.get("found"));
        assertNull(plainCtx.get("fullName"));
    }

    @Test
    public void testSummarizeMarkdownBody() {
        String raw = "<!-- comment -->\n## Summary\n"
                + "- Added native OS directory picking via `tauri-plugin-dialog` in [Studio](https://example.com).\n"
                + "![img](https://example.com/a.png)\n"
                + "```ts\nconst x = 1\n```\n"
                + "**On Tauri desktop sessions** this opens the native dialog cleanly.";
        String summary = GitHubPreviewService.summarizeMarkdownBody(raw, 220);
        assertFalse(summary.contains("comment"));
        assertFalse(summary.contains("const x = 1"));
        assertFalse(summary.contains("https://example.com"));
        assertTrue(summary.contains("Summary"));
        assertTrue(summary.contains("'tauri-plugin-dialog'"));
        assertTrue(summary.contains("Studio"));
        assertTrue(summary.contains("On Tauri desktop sessions"));

        String truncated = GitHubPreviewService.summarizeMarkdownBody(repeatWord("alpha ", 60), 50);
        assertTrue(truncated.endsWith(" ..."));
        assertTrue(truncated.length() <= 54);
    }

    @Test
    public void testFetchPreviewPullStatesAutoResolutionAndCache() throws Exception {
        final AtomicInteger hits = new AtomicInteger(0);
        stubServer = new StubHttpServer(req -> {
            hits.incrementAndGet();
            if ("/repos/LnYo-Cly/ai4j/pulls/372".equals(req.path)) {
                return StubResponse.json(200, "{"
                        + "\"number\":372,"
                        + "\"state\":\"open\","
                        + "\"draft\":false,"
                        + "\"merged\":false,"
                        + "\"title\":\"Add native folder picker to Studio workspace modal\","
                        + "\"html_url\":\"https://github.com/LnYo-Cly/ai4j/pull/372\","
                        + "\"head\":{\"ref\":\"task_61c42c97a13598bbc2f9275a71\"},"
                        + "\"base\":{\"ref\":\"main\"},"
                        + "\"user\":{\"login\":\"LnYo-Cly\"},"
                        + "\"body\":\"Added native OS directory picking via `tauri-plugin-dialog`.\","
                        + "\"labels\":[{\"name\":\"desktop\"}]"
                        + "}");
            }
            if ("/repos/LnYo-Cly/ai4j/pulls/371".equals(req.path)) {
                return StubResponse.json(200, "{"
                        + "\"number\":371,"
                        + "\"state\":\"closed\","
                        + "\"merged\":true,"
                        + "\"title\":\"Fix workspace removal\","
                        + "\"head\":{\"ref\":\"fix/ws\"},"
                        + "\"base\":{\"ref\":\"main\"},"
                        + "\"user\":{\"login\":\"LnYo-Cly\"},"
                        + "\"body\":\"Fixes default workspace removal.\""
                        + "}");
            }
            if ("/repos/LnYo-Cly/ai4j/pulls/373".equals(req.path)) {
                return StubResponse.json(200, "{"
                        + "\"number\":373,"
                        + "\"state\":\"open\","
                        + "\"draft\":true,"
                        + "\"title\":\"WIP draft feature\","
                        + "\"head\":{\"ref\":\"wip/draft\"},"
                        + "\"base\":{\"ref\":\"main\"},"
                        + "\"user\":{\"login\":\"octocat\"}"
                        + "}");
            }
            if ("/repos/LnYo-Cly/ai4j/issues/370".equals(req.path)) {
                return StubResponse.json(200, "{"
                        + "\"number\":370,"
                        + "\"state\":\"closed\","
                        + "\"title\":\"Hide composer placeholder during IME composition\","
                        + "\"html_url\":\"https://github.com/LnYo-Cly/ai4j/issues/370\","
                        + "\"user\":{\"login\":\"reporter\"},"
                        + "\"body\":\"Placeholder overlapped Chinese IME candidate text.\""
                        + "}");
            }
            if ("/repos/LnYo-Cly/ai4j/issues/372".equals(req.path)) {
                return StubResponse.json(200, "{"
                        + "\"number\":372,"
                        + "\"state\":\"open\","
                        + "\"title\":\"Add native folder picker to Studio workspace modal\","
                        + "\"pull_request\":{\"url\":\"https://api.github.com/repos/LnYo-Cly/ai4j/pulls/372\"}"
                        + "}");
            }
            return StubResponse.json(404, "{\"message\":\"Not Found\"}");
        });

        GitHubPreviewService service = new GitHubPreviewService(
                Collections.<String, String>emptyMap(),
                stubServer.baseUrl(),
                () -> null,
                60_000L,
                10_000L);

        // 1. Auto resolution for a PR fetches /issues/372 then /pulls/372
        Map<String, Object> pr = service.fetchPreview("LnYo-Cly", "ai4j", 372, "auto");
        assertEquals(Boolean.TRUE, pr.get("found"));
        assertEquals("pull", pr.get("kind"));
        assertEquals("open", pr.get("state"));
        assertEquals("Add native folder picker to Studio workspace modal", pr.get("title"));
        assertEquals("task_61c42c97a13598bbc2f9275a71", pr.get("headRef"));
        assertEquals("main", pr.get("baseRef"));
        assertEquals("LnYo-Cly", pr.get("author"));
        assertEquals("https://github.com/LnYo-Cly/ai4j/pull/372", pr.get("url"));
        assertTrue(String.valueOf(pr.get("bodyPreview")).contains("'tauri-plugin-dialog'"));
        @SuppressWarnings("unchecked")
        List<String> labels = (List<String>) pr.get("labels");
        assertEquals(Collections.singletonList("desktop"), labels);
        assertEquals(2, hits.get());

        // 2. Cache hit does not hit stub server again
        Map<String, Object> cached = service.fetchPreview("lnyo-cly", "AI4J", 372, "pull");
        assertEquals("open", cached.get("state"));
        assertEquals(2, hits.get());

        // 3. Merged & Draft PR states
        assertEquals("merged", service.fetchPreview("LnYo-Cly", "ai4j", 371, "pull").get("state"));
        assertEquals("draft", service.fetchPreview("LnYo-Cly", "ai4j", 373, "pull").get("state"));

        // 4. Issue resolution via auto + pull->issue fallback
        Map<String, Object> issue = service.fetchPreview("LnYo-Cly", "ai4j", 370, "pull");
        assertEquals(Boolean.TRUE, issue.get("found"));
        assertEquals("issue", issue.get("kind"));
        assertEquals("closed", issue.get("state"));
        assertEquals("reporter", issue.get("author"));
        assertNull(issue.get("headRef"));

        // 5. Not found returns structured found=false payload
        Map<String, Object> missing = service.fetchPreview("LnYo-Cly", "ai4j", 99999, "pull");
        assertEquals(Boolean.FALSE, missing.get("found"));
        assertEquals("not_found", missing.get("error"));
    }

    @Test
    public void testUnauthorizedTokenRetriesUnauthenticated() throws Exception {
        final AtomicInteger hits = new AtomicInteger(0);
        stubServer = new StubHttpServer(req -> {
            hits.incrementAndGet();
            if (req.authorization != null) {
                return StubResponse.json(401, "{\"message\":\"Bad credentials\"}");
            }
            return StubResponse.json(200, "{\"number\":10,\"state\":\"open\",\"title\":\"Public PR\",\"head\":{\"ref\":\"feat\"},\"base\":{\"ref\":\"main\"},\"user\":{\"login\":\"alice\"}}");
        });

        GitHubPreviewService service = new GitHubPreviewService(
                Collections.<String, String>emptyMap(),
                stubServer.baseUrl(),
                () -> "expired-token",
                60_000L,
                10_000L);

        Map<String, Object> pr = service.fetchPreview("octo", "demo", 10, "pull");
        assertEquals(Boolean.TRUE, pr.get("found"));
        assertEquals("Public PR", pr.get("title"));
        assertEquals(2, hits.get());
    }

    @Test
    public void testDaemonHttpRoutesContextAndPreview() throws Exception {
        stubServer = new StubHttpServer(req -> {
            if ("/repos/LnYo-Cly/ai4j/pulls/372".equals(req.path)) {
                return StubResponse.json(200, "{"
                        + "\"number\":372,"
                        + "\"state\":\"open\","
                        + "\"title\":\"Add native folder picker to Studio workspace modal\","
                        + "\"head\":{\"ref\":\"task_61c42c97\"},"
                        + "\"base\":{\"ref\":\"main\"},"
                        + "\"user\":{\"login\":\"LnYo-Cly\"},"
                        + "\"body\":\"Native dialog picker.\""
                        + "}");
            }
            return StubResponse.json(404, "{\"message\":\"Not Found\"}");
        });

        Path ws = tempFolder.newFolder("daemon-ws").toPath();
        Path dotGit = ws.resolve(".git");
        Files.createDirectories(dotGit);
        Files.write(dotGit.resolve("config"),
                "[remote \"origin\"]\n\turl = https://github.com/LnYo-Cly/ai4j.git\n".getBytes(StandardCharsets.UTF_8));

        try (Ai4jHttpDaemonServer daemon = new Ai4jHttpDaemonServer(
                "127.0.0.1",
                0,
                null,
                ws,
                Collections.<String, String>emptyMap(),
                new Properties(),
                null, null, null, null, null,
                ApprovalMode.SAFE,
                true,
                false,
                true,
                null)) {
            daemon.setGitHubPreviewService(new GitHubPreviewService(
                    Collections.<String, String>emptyMap(),
                    stubServer.baseUrl(),
                    () -> null,
                    60_000L,
                    10_000L));
            daemon.start();

            String base = "http://127.0.0.1:" + daemon.getPort();
            JsonNode ctx = httpGetJson(base + "/github/context");
            assertTrue(ctx.get("found").asBoolean());
            assertEquals("LnYo-Cly/ai4j", ctx.get("fullName").asText());

            // Implicit workspace owner/repo resolution when omitted from query
            JsonNode preview = httpGetJson(base + "/github/preview?number=372&kind=pull");
            assertTrue(preview.get("found").asBoolean());
            assertEquals("open", preview.get("state").asText());
            assertEquals("task_61c42c97", preview.get("headRef").asText());
            assertEquals("main", preview.get("baseRef").asText());

            // Invalid number returns HTTP 400
            HttpURLConnection bad = (HttpURLConnection) new URL(base + "/github/preview?owner=a&repo=b&number=abc").openConnection();
            assertEquals(400, bad.getResponseCode());
            bad.disconnect();
        }
    }

    private static JsonNode httpGetJson(String urlStr) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        try {
            assertEquals(200, conn.getResponseCode());
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = conn.getInputStream()) {
                byte[] buf = new byte[1024];
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                }
            }
            return CliJson.parseObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
        } finally {
            conn.disconnect();
        }
    }

    private static String repeatWord(String token, int count) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < count; i++) {
            sb.append(token);
        }
        return sb.toString();
    }

    private static final class StubRequest {
        final String path;
        final String authorization;

        StubRequest(String path, String authorization) {
            this.path = path;
            this.authorization = authorization;
        }
    }

    private static final class StubResponse {
        final int status;
        final String body;

        StubResponse(int status, String body) {
            this.status = status;
            this.body = body;
        }

        static StubResponse json(int status, String body) {
            return new StubResponse(status, body);
        }
    }

    private static final class StubHttpServer implements AutoCloseable {
        private final ServerSocket server;
        private final ExecutorService pool = Executors.newCachedThreadPool();
        private volatile boolean closed;

        StubHttpServer(final Function<StubRequest, StubResponse> handler) throws IOException {
            this.server = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
            pool.submit(new Runnable() {
                @Override
                public void run() {
                    while (!closed) {
                        try {
                            final Socket socket = server.accept();
                            pool.submit(new Runnable() {
                                @Override
                                public void run() {
                                    handle(socket, handler);
                                }
                            });
                        } catch (IOException ignored) {
                            break;
                        }
                    }
                }
            });
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getLocalPort();
        }

        private void handle(Socket socket, Function<StubRequest, StubResponse> handler) {
            try (Socket s = socket) {
                BufferedReader reader = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                String requestLine = reader.readLine();
                if (requestLine == null) {
                    return;
                }
                String[] parts = requestLine.split(" ");
                String path = parts.length >= 2 ? parts[1] : "/";
                String auth = null;
                String line;
                while ((line = reader.readLine()) != null && !line.isEmpty()) {
                    int colon = line.indexOf(':');
                    if (colon > 0 && "authorization".equalsIgnoreCase(line.substring(0, colon).trim())) {
                        auth = line.substring(colon + 1).trim();
                    }
                }
                StubResponse res = handler.apply(new StubRequest(path, auth));
                byte[] bytes = res.body.getBytes(StandardCharsets.UTF_8);
                OutputStream out = s.getOutputStream();
                String header = "HTTP/1.1 " + res.status + " OK\r\n"
                        + "Content-Type: application/json; charset=utf-8\r\n"
                        + "Content-Length: " + bytes.length + "\r\n"
                        + "Connection: close\r\n\r\n";
                out.write(header.getBytes(StandardCharsets.UTF_8));
                out.write(bytes);
                out.flush();
            } catch (IOException ignored) {
            }
        }

        @Override
        public void close() throws IOException {
            closed = true;
            server.close();
            pool.shutdownNow();
        }
    }
}
