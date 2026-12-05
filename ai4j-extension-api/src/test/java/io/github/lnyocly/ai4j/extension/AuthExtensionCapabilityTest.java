package io.github.lnyocly.ai4j.extension;

import org.junit.Assert;
import org.junit.Test;

public class AuthExtensionCapabilityTest {

    @Test
    public void authAndDirectoryCapabilitiesRoundTrip() {
        Assert.assertEquals(ExtensionCapability.AUTH, ExtensionCapability.fromId("auth"));
        Assert.assertEquals(ExtensionCapability.AUTH, ExtensionCapability.fromId(" AUTH "));
        Assert.assertEquals("auth", ExtensionCapability.AUTH.getId());

        Assert.assertEquals(ExtensionCapability.DIRECTORY, ExtensionCapability.fromId("directory"));
        Assert.assertEquals("directory", ExtensionCapability.DIRECTORY.getId());

        ExtensionManifest manifest = ExtensionManifest.builder()
                .id("sample-auth")
                .name("Sample Auth")
                .version("1.0.0")
                .vendor("ai4j")
                .capability(ExtensionCapability.AUTH)
                .capability(ExtensionCapability.DIRECTORY)
                .build();
        Assert.assertTrue(manifest.hasCapability(ExtensionCapability.AUTH));
        Assert.assertTrue(manifest.hasCapability(ExtensionCapability.DIRECTORY));
    }
}
