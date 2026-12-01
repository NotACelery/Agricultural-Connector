package dev.agriculturalconnector.transformer;

import dev.agriculturalconnector.core.CompatibilityCatalog;
import org.sinytra.connector.transformer.api.PatchRegistrar;
import org.sinytra.connector.transformer.api.TransformerContext;
import org.sinytra.connector.transformer.api.TransformerPlugin;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class AgriculturalTransformerPlugin implements TransformerPlugin {
    private static final Logger LOG = LoggerFactory.getLogger("AgriculturalConnector");

    public AgriculturalTransformerPlugin() {
        LOG.info("[AC] Connector transformer plugin discovered; no automatic unverified mixin patches");
    }

    @Override
    public String name() {
        return "agriculturalconnector:compat";
    }

    @Override
    public void registerPatches(PatchRegistrar registrar, TransformerContext context) {
        var jar = context.candidateJar();
        String id = jar.modMetadata().getId();
        for (var profile : CompatibilityCatalog.forMod(id)) {
            LOG.info("[AC] Connector candidate {} {} ({} mixin classes), profile {}: {}", id,
                    jar.modMetadata().getVersion().getFriendlyString(), jar.mixinClasses().size(), profile.id(), profile.status());
        }
    }
}
