package io.github.lnyocly.ai4j.extension.settings;

import io.github.lnyocly.ai4j.extension.Disposable;

import java.util.List;

/**
 * Microkernel registry for declarative extension settings sections.
 */
public interface SettingsRegistry {

    Disposable registerSection(ExtensionSettingsSection section);

    List<ExtensionSettingsSection> listSections();
}
