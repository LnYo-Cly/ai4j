package io.github.lnyocly.ai4j.harness.peer;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class A2aPayloadIntegrityGuardTest {

    @Test
    public void verifiesSha256OverExactUtf8BytesAndRejectsTampering() {
        String frozen = "{\"query\":\"explain slow query\",\"plan\":[\"read_explain\"]}";
        String hex = A2aPayloadIntegrityGuard.sha256Hex(frozen);
        assertEquals(64, hex.length());
        assertTrue(A2aPayloadIntegrityGuard.verifyPayloadDigest(frozen, "sha256:" + hex));
        assertTrue(A2aPayloadIntegrityGuard.verifyPayloadDigest(frozen.getBytes(StandardCharsets.UTF_8), hex));
        assertFalse(A2aPayloadIntegrityGuard.verifyPayloadDigest(frozen + " ", "sha256:" + hex));
        assertFalse(A2aPayloadIntegrityGuard.verifyPayloadDigest(frozen, "sha256:deadbeef"));
    }

    @Test
    public void blocksWriteMutationToolsAndAllowsOnlyReadOnlyAllowlist() {
        List<String> allowed = Arrays.asList("read_file", "search_docs", "query_metrics");
        assertTrue(A2aPayloadIntegrityGuard.isToolPermitted("read_file", allowed));
        assertTrue(A2aPayloadIntegrityGuard.isToolPermitted("QUERY_METRICS", allowed));

        assertFalse(A2aPayloadIntegrityGuard.isToolPermitted("sql_write", allowed));
        assertFalse(A2aPayloadIntegrityGuard.isToolPermitted("db_mutate", allowed));
        assertFalse(A2aPayloadIntegrityGuard.isToolPermitted("file_write", allowed));
        assertFalse(A2aPayloadIntegrityGuard.isToolPermitted("shell_exec", allowed));
        assertFalse(A2aPayloadIntegrityGuard.isToolPermitted("list_secrets", allowed));
        assertFalse(A2aPayloadIntegrityGuard.isToolPermitted("sql_write", Collections.singletonList("sql_write")));
    }

    @Test
    public void enforcesStrictLoopbackBindHostAndRejectsWildcardOrLan() {
        assertEquals("127.0.0.1", A2aPayloadIntegrityGuard.requireLoopbackBindHost(null));
        assertEquals("127.0.0.1", A2aPayloadIntegrityGuard.requireLoopbackBindHost("127.0.0.1"));
        assertEquals("127.0.0.1", A2aPayloadIntegrityGuard.requireLoopbackBindHost("localhost"));
        assertEquals("::1", A2aPayloadIntegrityGuard.requireLoopbackBindHost("::1"));

        for (String bad : new String[]{"0.0.0.0", "::", "192.168.1.25", "10.0.0.5", "expert.internal"}) {
            try {
                A2aPayloadIntegrityGuard.requireLoopbackBindHost(bad);
                fail("Expected non-loopback rejection for " + bad);
            } catch (IllegalArgumentException ex) {
                assertTrue(ex.getMessage().contains(A2aPayloadIntegrityGuard.ERROR_NON_LOOPBACK_BIND_FORBIDDEN));
            }
        }
    }

    @Test
    public void detectsForbiddenMonetaryFieldsPerD22() {
        Map<String, Object> clean = new LinkedHashMap<String, Object>();
        clean.put("quotaGroupLabel", "rd-readonly");
        clean.put("dailyCallLimit", Integer.valueOf(50));
        assertNull(A2aPayloadIntegrityGuard.findForbiddenMonetaryField(clean));

        Map<String, Object> withPrice = new LinkedHashMap<String, Object>(clean);
        withPrice.put("unitPrice", Double.valueOf(0.05));
        assertNotNull(A2aPayloadIntegrityGuard.findForbiddenMonetaryField(withPrice));
    }
}
