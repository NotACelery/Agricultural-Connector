package dev.agriculturalconnector.bootstrap;

import net.neoforged.fml.jarcontents.JarContents;
import net.neoforged.neoforgespi.language.IConfigurable;
import net.neoforged.neoforgespi.locating.IModFile;
import net.neoforged.neoforgespi.locating.ModFileDiscoveryAttributes;
import org.sinytra.connector.locator.ConnectorModFileReader;
import org.sinytra.connector.transformer.jar.MetadataReader;
import org.sinytra.connector.util.ConnectorUtil;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

final class ConnectorRuntime {
    private ConnectorRuntime() {}

    static boolean enabled() {
        return ConnectorUtil.SHOULD_ENABLE.get();
    }

    static IModFile createCandidate(Path path, String expectedId, ModFileDiscoveryAttributes attributes) throws IOException {
        JarContents contents = JarContents.ofPath(path);
        try {
            var metadata = MetadataReader.readModMetadata(contents);
            if (metadata == null || !expectedId.equals(metadata.getId()) || ConnectorUtil.DISABLED_MODS.contains(metadata.getId())) {
                throw new IOException("Unexpected Connector metadata for " + path);
            }
            var flag = metadata.getCustomValue("launchpad:compatible");
            if (flag != null && flag.getAsBoolean()) {
                throw new IOException("Launchpad opt-in remained enabled");
            }
            IConfigurable config = new IConfigurable() {
                @Override
                public <T> Optional<T> getConfigElement(String... keys) {
                    return Optional.empty();
                }

                @Override
                public List<? extends IConfigurable> getConfigList(String... keys) {
                    return List.of();
                }
            };
            return IModFile.create(contents, file -> new ConnectorModFileReader.StubModFileInfo(file, metadata, config), IModFile.Type.MOD,
                    attributes);
        } catch (IOException | RuntimeException | LinkageError e) {
            try {
                contents.close();
            } catch (IOException close) {
                e.addSuppressed(close);
            }
            throw e;
        }
    }
}
