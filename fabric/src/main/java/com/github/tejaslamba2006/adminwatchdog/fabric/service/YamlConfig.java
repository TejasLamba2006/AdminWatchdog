package com.github.tejaslamba2006.adminwatchdog.fabric.service;

import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.emitter.Emitter;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.Tag;
import org.yaml.snakeyaml.resolver.Resolver;
import org.yaml.snakeyaml.serializer.Serializer;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Read-only, dotted-path view over a YAML document, shaped like Bukkit's FileConfiguration getters. */
public final class YamlConfig {

    private final Map<String, Object> root;

    private YamlConfig(Map<String, Object> root) {
        this.root = root;
    }

    public static YamlConfig load(Path file) throws IOException {
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            return parse(reader);
        }
    }

    public static YamlConfig load(InputStream in) throws IOException {
        try (Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            return parse(reader);
        }
    }

    @SuppressWarnings("unchecked")
    private static YamlConfig parse(Reader reader) {
        Object loaded = new Yaml().load(reader);
        return new YamlConfig(loaded instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of());
    }

    private Object get(String path) {
        Object cur = root;
        for (String part : path.split("\\.")) {
            if (!(cur instanceof Map<?, ?> m)) {
                return null;
            }
            cur = m.get(part);
        }
        return cur;
    }

    public boolean contains(String path) {
        return get(path) != null;
    }

    public boolean getBoolean(String path, boolean def) {
        Object v = get(path);
        if (v instanceof Boolean b) {
            return b;
        }
        return v instanceof String s ? Boolean.parseBoolean(s) : def;
    }

    public String getString(String path) {
        return getString(path, null);
    }

    public String getString(String path, String def) {
        Object v = get(path);
        return v == null || v instanceof Map<?, ?> || v instanceof List<?> ? def : v.toString();
    }

    public int getInt(String path, int def) {
        return (int) getLong(path, def);
    }

    public long getLong(String path, long def) {
        Object v = get(path);
        if (v instanceof Number n) {
            return n.longValue();
        }
        try {
            return v instanceof String s ? Long.parseLong(s.trim()) : def;
        } catch (NumberFormatException e) {
            return def;
        }
    }

    public double getDouble(String path, double def) {
        Object v = get(path);
        if (v instanceof Number n) {
            return n.doubleValue();
        }
        try {
            return v instanceof String s ? Double.parseDouble(s.trim()) : def;
        } catch (NumberFormatException e) {
            return def;
        }
    }

    public List<String> getStringList(String path) {
        if (!(get(path) instanceof List<?> list)) {
            return List.of();
        }
        List<String> out = new ArrayList<>(list.size());
        for (Object o : list) {
            if (o != null) {
                out.add(o.toString());
            }
        }
        return out;
    }

    /** Child keys of the section at {@code path} ("" = root); empty if absent or not a section. */
    public Set<String> getKeys(String path) {
        Object v = path.isEmpty() ? root : get(path);
        if (!(v instanceof Map<?, ?> m)) {
            return Collections.emptySet();
        }
        Set<String> keys = new LinkedHashSet<>();
        for (Object k : m.keySet()) {
            keys.add(String.valueOf(k));
        }
        return keys;
    }

    /**
     * Adds every key present in {@code defaults} but missing in {@code file}, keeping the file's
     * existing comments and values (new keys bring their default comments). If {@code version} is
     * non-null, also sets the top-level {@code config-version}. Returns the dotted paths added.
     */
    public static List<String> mergeMissing(Path file, InputStream defaults, Integer version) throws IOException {
        LoaderOptions lo = new LoaderOptions();
        lo.setProcessComments(true);
        Node current;
        Node def;
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            current = new Yaml(lo).compose(r);
        }
        try (Reader r = new InputStreamReader(defaults, StandardCharsets.UTF_8)) {
            def = new Yaml(lo).compose(r);
        }
        List<String> added = new ArrayList<>();
        if (!(def instanceof MappingNode defMap)) {
            return added;
        }
        MappingNode curMap;
        if (current instanceof MappingNode m) {
            curMap = m;
            merge(curMap, defMap, "", added);
        } else {
            curMap = defMap;
        }
        if (version != null) {
            setVersion(curMap, version);
        }
        if (added.isEmpty() && version == null) {
            return added;
        }
        DumperOptions dumpOpts = new DumperOptions();
        dumpOpts.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        dumpOpts.setProcessComments(true);
        dumpOpts.setIndent(2);
        dumpOpts.setSplitLines(false);
        dumpOpts.setAllowUnicode(true);
        StringWriter out = new StringWriter();
        Serializer serializer = new Serializer(new Emitter(out, dumpOpts), new Resolver(), dumpOpts, null);
        serializer.open();
        serializer.serialize(curMap);
        serializer.close();
        Files.writeString(file, out.toString(), StandardCharsets.UTF_8);
        return added;
    }

    private static void merge(MappingNode cur, MappingNode def, String path, List<String> added) {
        for (NodeTuple dt : def.getValue()) {
            if (!(dt.getKeyNode() instanceof ScalarNode dk)) {
                continue;
            }
            NodeTuple match = null;
            for (NodeTuple ct : cur.getValue()) {
                if (ct.getKeyNode() instanceof ScalarNode ck && ck.getValue().equals(dk.getValue())) {
                    match = ct;
                    break;
                }
            }
            String full = path.isEmpty() ? dk.getValue() : path + "." + dk.getValue();
            if (match == null) {
                cur.getValue().add(dt);
                added.add(full);
            } else if (match.getValueNode() instanceof MappingNode cm && dt.getValueNode() instanceof MappingNode dm) {
                merge(cm, dm, full, added);
            }
        }
    }

    private static void setVersion(MappingNode root, int version) {
        List<NodeTuple> tuples = root.getValue();
        for (int i = 0; i < tuples.size(); i++) {
            NodeTuple t = tuples.get(i);
            if (t.getKeyNode() instanceof ScalarNode k && k.getValue().equals("config-version")) {
                ScalarNode old = t.getValueNode() instanceof ScalarNode s ? s : null;
                ScalarNode nv = new ScalarNode(Tag.INT, Integer.toString(version), null, null,
                        DumperOptions.ScalarStyle.PLAIN);
                if (old != null) {
                    nv.setBlockComments(old.getBlockComments());
                    nv.setInLineComments(old.getInLineComments());
                    nv.setEndComments(old.getEndComments());
                }
                tuples.set(i, new NodeTuple(t.getKeyNode(), nv));
                return;
            }
        }
        tuples.add(new NodeTuple(new ScalarNode(Tag.STR, "config-version", null, null, DumperOptions.ScalarStyle.PLAIN),
                new ScalarNode(Tag.INT, Integer.toString(version), null, null, DumperOptions.ScalarStyle.PLAIN)));
    }
}
