package io.github.lnyocly.ai4j.harness;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Lightweight relation graph for transitive {@code PARENT_OF} and bidirectional
 * {@code DEPENDS_ON} pair exclusions during surface overlap projection.
 */
final class SurfaceOverlapRelationGraph {

    private final Map<String, Set<String>> parentToChildren = new HashMap<String, Set<String>>();
    private final Map<String, Set<String>> childToParents = new HashMap<String, Set<String>>();
    private final Map<String, Set<String>> dependsOut = new HashMap<String, Set<String>>();

    SurfaceOverlapRelationGraph(List<RelationRecord> relations) {
        if (relations == null) {
            return;
        }
        for (RelationRecord rel : relations) {
            if (rel == null || rel.getType() == null
                    || rel.getFromId() == null || rel.getToId() == null) {
                continue;
            }
            if (rel.getFromKind() != EntityKind.TASK || rel.getToKind() != EntityKind.TASK) {
                continue;
            }
            if (rel.getType() == RelationType.PARENT_OF) {
                addEdge(parentToChildren, rel.getFromId(), rel.getToId());
                addEdge(childToParents, rel.getToId(), rel.getFromId());
            } else if (rel.getType() == RelationType.DEPENDS_ON) {
                addEdge(dependsOut, rel.getFromId(), rel.getToId());
            }
        }
    }

    boolean isExcludedPair(String a, String b) {
        if (isReachable(parentToChildren, a, b) || isReachable(parentToChildren, b, a)) {
            return true;
        }
        return isReachable(dependsOut, a, b) || isReachable(dependsOut, b, a);
    }

    Set<String> ancestorsOf(String id) {
        return reachableAll(childToParents, id);
    }

    Set<String> descendantsOf(String id) {
        return reachableAll(parentToChildren, id);
    }

    private static void addEdge(Map<String, Set<String>> map, String from, String to) {
        Set<String> set = map.get(from);
        if (set == null) {
            set = new HashSet<String>();
            map.put(from, set);
        }
        set.add(to);
    }

    private static boolean isReachable(Map<String, Set<String>> adj, String start, String target) {
        Set<String> visited = new HashSet<String>();
        Deque<String> queue = new ArrayDeque<String>();
        queue.add(start);
        visited.add(start);
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            Set<String> next = adj.get(cur);
            if (next == null) {
                continue;
            }
            for (String n : next) {
                if (n.equals(target)) {
                    return true;
                }
                if (visited.add(n)) {
                    queue.add(n);
                }
            }
        }
        return false;
    }

    private static Set<String> reachableAll(Map<String, Set<String>> adj, String start) {
        Set<String> visited = new HashSet<String>();
        Deque<String> queue = new ArrayDeque<String>();
        queue.add(start);
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            Set<String> next = adj.get(cur);
            if (next == null) {
                continue;
            }
            for (String n : next) {
                if (visited.add(n)) {
                    queue.add(n);
                }
            }
        }
        return visited;
    }
}
