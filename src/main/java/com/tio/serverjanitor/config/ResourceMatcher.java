package com.tio.serverjanitor.config;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;

import com.tio.serverjanitor.ServerJanitor;

import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;

/**
 * Immutable, pre-compiled resource matcher supporting:
 * <ul>
 *     <li>Exact resource IDs (e.g. {@code minecraft:nether_star})</li>
 *     <li>Namespace wildcards (e.g. {@code sophisticatedbackpacks:*})</li>
 *     <li>Registry tags (e.g. {@code #minecraft:shulker_boxes}, {@code #c:ores})</li>
 * </ul>
 */
public final class ResourceMatcher<T> {
    private static final ResourceMatcher<?> EMPTY =
            new ResourceMatcher<>(Set.of(), Set.of(), Set.of(), List.of());

    private final Set<ResourceLocation> exactIds;
    private final Set<String> wildcardNamespaces;
    private final Set<TagKey<T>> tags;
    private final List<String> canonicalRules;

    private ResourceMatcher(
            Set<ResourceLocation> exactIds,
            Set<String> wildcardNamespaces,
            Set<TagKey<T>> tags,
            List<String> canonicalRules) {
        this.exactIds = exactIds;
        this.wildcardNamespaces = wildcardNamespaces;
        this.tags = tags;
        this.canonicalRules = canonicalRules;
    }

    @SuppressWarnings("unchecked")
    public static <T> ResourceMatcher<T> empty() {
        return (ResourceMatcher<T>) EMPTY;
    }

    public static String normalizeRule(String raw) {
        return raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * Validates and canonicalizes a rule string into one of {@code ns:path}, {@code ns:*}, or {@code #ns:path}.
     */
    public static Optional<String> canonicalizeRule(String raw) {
        String normalized = normalizeRule(raw);
        if (normalized.isEmpty()) {
            return Optional.empty();
        }
        if (normalized.startsWith("#")) {
            String tagText = normalized.substring(1);
            if (tagText.isEmpty()) {
                return Optional.empty();
            }
            ResourceLocation tagId = parseValidResourceLocation(tagText);
            return tagId != null ? Optional.of("#" + tagId) : Optional.empty();
        }
        if (normalized.endsWith(":*")) {
            String namespace = normalized.substring(0, normalized.length() - 2);
            if (!namespace.isEmpty() && ResourceLocation.isValidNamespace(namespace)) {
                return Optional.of(namespace + ":*");
            }
            return Optional.empty();
        }
        ResourceLocation id = parseValidResourceLocation(normalized);
        return id != null ? Optional.of(id.toString()) : Optional.empty();
    }

    public static boolean isValidRule(String raw) {
        return canonicalizeRule(raw).isPresent();
    }

    public static <T> ResourceMatcher<T> compile(
            ResourceKey<? extends Registry<T>> registryKey,
            Collection<String> rawEntries) {
        return compile(
                registryKey,
                rawEntries,
                invalid -> ServerJanitor.LOGGER.warn(
                        "[ServerJanitor] Ignoring invalid resource matcher rule '{}' for registry {}",
                        invalid,
                        registryKey.location()));
    }

    public static <T> ResourceMatcher<T> compile(
            ResourceKey<? extends Registry<T>> registryKey,
            Collection<String> rawEntries,
            Consumer<String> onInvalidEntry) {
        Objects.requireNonNull(registryKey, "registryKey");
        if (rawEntries == null || rawEntries.isEmpty()) {
            return empty();
        }

        Set<ResourceLocation> exact = new LinkedHashSet<>();
        Set<String> wildcards = new LinkedHashSet<>();
        Set<TagKey<T>> tagKeys = new LinkedHashSet<>();
        Set<String> rules = new LinkedHashSet<>();

        for (String raw : rawEntries) {
            Optional<String> parsed = canonicalizeRule(raw);
            if (parsed.isEmpty()) {
                if (onInvalidEntry != null) {
                    onInvalidEntry.accept(raw);
                }
                continue;
            }
            String canonical = parsed.get();
            rules.add(canonical);
            if (canonical.startsWith("#")) {
                ResourceLocation tagId = ResourceLocation.tryParse(canonical.substring(1));
                if (tagId != null) {
                    tagKeys.add(TagKey.create(registryKey, tagId));
                }
            } else if (canonical.endsWith(":*")) {
                wildcards.add(canonical.substring(0, canonical.length() - 2));
            } else {
                ResourceLocation id = ResourceLocation.tryParse(canonical);
                if (id != null) {
                    exact.add(id);
                }
            }
        }

        if (rules.isEmpty()) {
            return empty();
        }

        return new ResourceMatcher<>(
                Set.copyOf(exact),
                Set.copyOf(wildcards),
                Set.copyOf(tagKeys),
                List.copyOf(rules));
    }

    public boolean matches(Holder<T> holder) {
        if (holder == null || isEmpty()) {
            return false;
        }
        ResourceLocation id = holder.unwrapKey().map(ResourceKey::location).orElse(null);
        return matches(id, holder::is);
    }

    public boolean matches(ResourceLocation id, Predicate<TagKey<T>> tagPredicate) {
        if (isEmpty()) {
            return false;
        }
        if (id != null) {
            if (exactIds.contains(id)) {
                return true;
            }
            if (wildcardNamespaces.contains(id.getNamespace())) {
                return true;
            }
        }
        if (tagPredicate != null && !tags.isEmpty()) {
            for (TagKey<T> tag : tags) {
                if (tagPredicate.test(tag)) {
                    return true;
                }
            }
        }
        return false;
    }

    public boolean matchesIdOnly(ResourceLocation id) {
        return matches(id, null);
    }

    public boolean isEmpty() {
        return exactIds.isEmpty() && wildcardNamespaces.isEmpty() && tags.isEmpty();
    }

    public Set<ResourceLocation> exactIds() {
        return exactIds;
    }

    public Set<String> wildcardNamespaces() {
        return wildcardNamespaces;
    }

    public Set<TagKey<T>> tags() {
        return tags;
    }

    public List<String> canonicalRules() {
        return canonicalRules;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof ResourceMatcher<?> that)) {
            return false;
        }
        return exactIds.equals(that.exactIds)
                && wildcardNamespaces.equals(that.wildcardNamespaces)
                && tags.equals(that.tags);
    }

    @Override
    public int hashCode() {
        return Objects.hash(exactIds, wildcardNamespaces, tags);
    }

    @Override
    public String toString() {
        return "ResourceMatcher" + canonicalRules;
    }

    private static ResourceLocation parseValidResourceLocation(String text) {
        if (text.endsWith(":")) {
            return null;
        }
        ResourceLocation parsed = ResourceLocation.tryParse(text);
        if (parsed == null || parsed.getNamespace().isEmpty() || parsed.getPath().isEmpty()) {
            return null;
        }
        return parsed;
    }
}
