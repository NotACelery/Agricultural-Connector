package dev.agriculturalconnector.bootstrap;

import dev.agriculturalconnector.core.CompatibilityCatalog;
import dev.agriculturalconnector.core.JarWorkspace;
import dev.agriculturalconnector.core.LocalProfile;
import dev.agriculturalconnector.core.MetadataPatch;
import net.neoforged.fml.jarcontents.JarContents;
import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforgespi.locating.IModFile;
import net.neoforged.neoforgespi.locating.IModFileReader;
import net.neoforged.neoforgespi.locating.ModFileDiscoveryAttributes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class EarlyReader implements IModFileReader {
    private static final Logger LOG = LoggerFactory.getLogger("AgriculturalConnector");
    private static final String CONNECTOR_VERSION = "3.0.0-beta.7+26.1.2";

    public EarlyReader() {
        LOG.info("[AC] Early reader discovered (0.1.0-alpha.2, priority {})", getPriority());
    }

    @Override
    public int getPriority() {
        return 600;
    }

    @Override
    public IModFile read(JarContents jar, ModFileDiscoveryAttributes attributes) {
        boolean fdrEnabled = Boolean.parseBoolean(System.getProperty("agriculturalconnector.fdrLaunchpadFix", "true"));
        String profilePath = System.getProperty("agriculturalconnector.localProfile", "");
        if (!fdrEnabled && profilePath.isBlank()) {
            return null;
        }
        if (!"26.1.2".equals(FMLLoader.getCurrent().getVersionInfo().mcVersion())) {
            return null;
        }
        if (attributes.parent() != null) {
            return null;
        }
        Path source = jar.getPrimaryPath();
        if (!Files.isRegularFile(source) || !jar.containsFile(JarWorkspace.METADATA)) {
            return null;
        }
        try {
            MetadataPatch.Result candidate;
            LocalProfile local = null;
            var resource = jar.get(JarWorkspace.METADATA);
            if (resource == null) {
                return null;
            }
            try (var input = resource.open()) {
                candidate = MetadataPatch.evaluate(input.readNBytes(1_048_577));
            } catch (IOException e) {
                LOG.debug("[AC] Cannot inspect candidate {}; leaving to original readers", source, e);
                return null;
            }
            boolean fdr = fdrEnabled && candidate.changed();
            if (!fdr && !profilePath.isBlank() && candidate.id() != null && CompatibilityCatalog.isLocalTarget(candidate.id())) {
                Path profileFile = Path.of(profilePath);
                if (!profileFile.isAbsolute()) {
                    profileFile = FMLPaths.GAMEDIR.get().resolve(profileFile);
                }
                LocalProfile loaded = LocalProfile.load(profileFile);
                if (loaded.id().equals(candidate.id())) {
                    if (!loaded.matches(source)) {
                        throw new IOException("Local profile selected for this mod but the JAR SHA-256 differs");
                    }
                    local = loaded;
                }
            }
            if (!fdr && local == null) {
                return null;
            }
            Class<?> connector;
            try {
                connector = Class.forName("org.sinytra.connector.locator.ConnectorModFileReader", false, getClass().getClassLoader());
            } catch (ClassNotFoundException e) {
                LOG.warn("[AC] {} matched but Connector is absent; not modifying discovery", candidate.id() + " " + candidate.version());
                return null;
            }
            String installed = connectorVersion(connector);
            if (!CONNECTOR_VERSION.equals(installed)) {
                LOG.warn("[AC] Unsupported Connector version {} (expected {}); not modifying discovery", installed, CONNECTOR_VERSION);
                return null;
            }
            if (!ConnectorRuntime.enabled()) {
                LOG.warn("[AC] Connector is not enabled; not modifying discovery");
                return null;
            }
            Path cache = FMLPaths.GAMEDIR.get().resolve(".cache/agriculturalconnector");
            JarWorkspace.Prepared prepared = local == null ? JarWorkspace.prepare(source, cache) : local.prepare(source,
                    FMLPaths.GAMEDIR.get().resolve("mods"), cache);
            if (!prepared.changed()) {
                throw new IOException("Candidate metadata changed during discovery");
            }
            IModFile result = ConnectorRuntime.createCandidate(prepared.path(), candidate.id(), attributes.withReader(this));
            try {
                jar.close();
            } catch (IOException close) {
                LOG.warn("[AC] Could not close original JAR handle {}", source, close);
            }
            LOG.info("[AC] {} APPLIED {} {}: {} -> {}; source SHA-256 {}", local == null ? MetadataPatch.PROFILE : local.profileId(), candidate.id(),
                    prepared.version(), source.getFileName(), prepared.path(), prepared.originalSha256());
            return result;
        } catch (IOException | RuntimeException | LinkageError e) {
            throw new IllegalStateException("[AC] Early routing failed for " + source + "; disable the experimental fix with -Dagriculturalconnector.fdrLaunchpadFix=false and remove any localProfile JVM argument", e);
        }
    }

    private static String connectorVersion(Class<?> connector) {
        String version = connector.getPackage().getImplementationVersion();
        if (version != null) {
            return version;
        }
        try {
            var domain = connector.getProtectionDomain();
            if (domain == null || domain.getCodeSource() == null) {
                return null;
            }
            var uri = domain.getCodeSource().getLocation().toURI();
            if (!"file".equals(uri.getScheme())) {
                return null;
            }
            try (var jar = new java.util.jar.JarFile(Path.of(uri).toFile())) {
                var manifest = jar.getManifest();
                return manifest == null ? null : manifest.getMainAttributes().getValue("Implementation-Version");
            }
        } catch (Exception e) {
            LOG.debug("[AC] Cannot verify Connector version from code source", e);
            return null;
        }
    }
}
