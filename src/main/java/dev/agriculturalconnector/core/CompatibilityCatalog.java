package dev.agriculturalconnector.core;

import java.util.List;

public final class CompatibilityCatalog {
    private CompatibilityCatalog() {}

    public record Profile(String id, List<String> modIds, String status) {
        public boolean matches(String modId) {
            return modIds.contains(modId);
        }
    }

    private static final List<Profile> PROFILES = List.of(
            new Profile(MetadataPatch.PROFILE, List.of("farmersdelight"), "built-in routing; runtime unverified"),
            new Profile("mndr-native-fd", List.of("mynethersdelight"), "local experimental field/dependency engine; mapping pending"),
            new Profile("mndr-strider", List.of("mynethersdelight"), "diagnostic; transformation target pending"),
            new Profile("delightful-loot", List.of("delightful"), "local experimental mixin selector engine; mapping pending"),
            new Profile("hearth-harvest-loot", List.of("hearthandharvest", "hearth_and_harvest"),
                    "local experimental mixin selector engine; mapping pending"));

    public static List<Profile> forMod(String id) {
        return PROFILES.stream().filter(p -> p.matches(id)).toList();
    }

    public static boolean isLocalTarget(String id) {
        return !"farmersdelight".equals(id) && !forMod(id).isEmpty();
    }
}
