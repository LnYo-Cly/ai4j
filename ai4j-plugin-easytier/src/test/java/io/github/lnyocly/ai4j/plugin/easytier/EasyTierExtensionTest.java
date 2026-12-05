package io.github.lnyocly.ai4j.plugin.easytier;

import io.github.lnyocly.ai4j.extension.Ai4jExtension;
import io.github.lnyocly.ai4j.extension.ExtensionCapability;
import io.github.lnyocly.ai4j.extension.ExtensionRegistry;
import io.github.lnyocly.ai4j.extension.validation.ExtensionValidationReport;
import io.github.lnyocly.ai4j.extension.validation.ExtensionValidator;
import org.junit.Test;

import java.util.Optional;
import java.util.ServiceLoader;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class EasyTierExtensionTest {

    @Test
    public void testServiceLoaderDiscoveryAndDisposableCleanup() {
        EasyTierExtension discovered = null;
        for (Ai4jExtension ext : ServiceLoader.load(Ai4jExtension.class)) {
            if (ext instanceof EasyTierExtension && EasyTierExtension.EXTENSION_ID.equals(ext.manifest().getId())) {
                discovered = (EasyTierExtension) ext;
                break;
            }
        }
        assertTrue("EasyTierExtension must be discoverable via ServiceLoader", discovered != null);
        assertTrue(discovered.manifest().hasCapability(ExtensionCapability.TOOL));

        EasyTierMeshServiceTest.MockRunner mockRunner = new EasyTierMeshServiceTest.MockRunner();
        EasyTierConfig cfg = EasyTierConfig.builder().networkName("cordis-mesh").build();
        EasyTierExtension extension = new EasyTierExtension(cfg, mockRunner);

        ExtensionRegistry registry = ExtensionRegistry.of(extension)
                .enable(EasyTierExtension.EXTENSION_ID);

        ExtensionValidationReport report = ExtensionValidator.validate(registry, EasyTierExtension.EXTENSION_ID);
        assertTrue("Expected zero validation errors", report.isValid());

        Optional<EasyTierMeshService> meshOpt = registry.findService(EasyTierExtension.MESH_SERVICE_KEY);
        assertTrue(meshOpt.isPresent());

        EasyTierMeshService mesh = meshOpt.get();
        EasyTierStatus started = mesh.start(cfg);
        assertEquals(EasyTierState.CONNECTED, started.getState());
        assertEquals(1, mockRunner.startCalls.get());
        assertEquals(0, mockRunner.stopCalls.get());

        // Disabling extension invokes Disposable + onStop, cleanly stopping managed easytier-core
        registry.disable(EasyTierExtension.EXTENSION_ID);
        assertEquals(1, mockRunner.stopCalls.get());
        assertTrue(extension.isStopped());
        assertFalse(registry.findService(EasyTierExtension.MESH_SERVICE_KEY).isPresent());
        assertFalse(mesh.healthCheck());
    }

    @Test
    public void testDiscoverViaRegistryAndDisableCleanly() {
        ExtensionRegistry registry = ExtensionRegistry.discover()
                .enable(EasyTierExtension.EXTENSION_ID);
        assertTrue(registry.findService(EasyTierExtension.MESH_SERVICE_KEY).isPresent());
        registry.disable(EasyTierExtension.EXTENSION_ID);
        assertFalse(registry.findService(EasyTierExtension.MESH_SERVICE_KEY).isPresent());
    }
}
