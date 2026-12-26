package com.butterflugel.mediaplayer;

import android.net.Uri;
import android.util.AtomicFile;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class Library {
    static final class Node {
        final Uri uri, tree;
        final String name, type;
        final boolean folder;
        boolean expanded, loading, failed;
        List<Node> children;
        JSONArray pendingOpen;

        Node(Uri uri, Uri tree, String name, String type, boolean folder) {
            this.uri = uri;
            this.tree = tree;
            this.name = name;
            this.type = type;
            this.folder = folder;
        }

        boolean is(String kind) {
            return type.startsWith(kind + "/");
        }

        String kind() {
            return folder ? "folder" : is("video") ? "video" : is("audio") ? "audio" : "image";
        }

        JSONObject toJson() throws JSONException {
            JSONObject o = new JSONObject();
            o.put("uri", uri.toString());
            if (tree != null) o.put("tree", tree.toString());
            o.put("name", name);
            o.put("type", type);
            o.put("folder", folder);
            o.put("expanded", expanded);
            JSONArray open = children == null ? pendingOpen : openChildren();
            if (open != null) o.put("open", open);
            return o;
        }

        JSONArray openChildren() throws JSONException {
            JSONArray open = new JSONArray();
            for (Node child : children) if (child.folder && child.expanded) open.put(child.toJson());
            return open;
        }

        static Node fromJson(JSONObject o) throws JSONException {
            String tree = o.optString("tree");
            Node node = new Node(Uri.parse(o.getString("uri")), tree.isEmpty() ? null : Uri.parse(tree),
                    o.optString("name", "Media"), o.optString("type"), o.optBoolean("folder"));
            node.expanded = o.optBoolean("expanded");
            node.pendingOpen = o.optJSONArray("open");
            return node;
        }
    }

    static final class Tab {
        final List<Node> roots = new ArrayList<>();
        int scroll, number;

        String title() {
            if (roots.isEmpty()) return number > 1 ? "New tab-" + number : "New tab";
            if (roots.size() == 1) return roots.get(0).name;
            return roots.size() + " items";
        }

        JSONObject toJson() throws JSONException {
            JSONObject o = new JSONObject();
            JSONArray list = new JSONArray();
            for (Node node : roots) list.put(node.toJson());
            o.put("roots", list);
            o.put("scroll", scroll);
            o.put("number", number);
            return o;
        }

        static Tab fromJson(JSONObject o) throws JSONException {
            Tab tab = new Tab();
            JSONArray list = o.getJSONArray("roots");
            for (int i = 0; i < list.length(); i++) tab.roots.add(Node.fromJson(list.getJSONObject(i)));
            tab.scroll = o.optInt("scroll");
            tab.number = o.optInt("number");
            return tab;
        }
    }

    static Comparator<Node> order(int sort) {
        Comparator<Node> byName = (a, b) -> a.name.compareToIgnoreCase(b.name);
        Comparator<Node> chosen = byName;
        if (sort == 1) chosen = byName.reversed();
        if (sort == 2) chosen = (a, b) -> a.type.equals(b.type) ? byName.compare(a, b) : a.type.compareTo(b.type);
        Comparator<Node> then = chosen;
        return (a, b) -> a.folder == b.folder ? then.compare(a, b) : a.folder ? -1 : 1;
    }

    static void sort(List<Node> nodes, Comparator<Node> order) {
        nodes.sort(order);
        for (Node node : nodes) if (node.children != null) sort(node.children, order);
    }

    static String read(File file) {
        try {
            return new String(new AtomicFile(file).readFully(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    static void write(File file, String value) {
        AtomicFile target = new AtomicFile(file);
        FileOutputStream out = null;
        try {
            out = target.startWrite();
            out.write(value.getBytes(StandardCharsets.UTF_8));
            target.finishWrite(out);
        } catch (Exception e) {
            if (out != null) target.failWrite(out);
        }
    }
}
