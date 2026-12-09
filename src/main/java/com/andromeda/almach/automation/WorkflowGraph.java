package com.andromeda.almach.automation;

import com.andromeda.almach.shared.ApiError;

import java.math.BigDecimal;
import java.util.*;

record WorkflowGraph(List<Node> nodes, List<Edge> edges) {
    private static final Map<String, Set<String>> TYPES = Map.of(
            "trigger", Set.of("PAYABLE_DUE", "BUDGET_SUBMITTED", "EXPENSE_CONFIRMED"),
            "condition", Set.of("IS_OPEN", "AMOUNT_AT_LEAST"),
            "action", Set.of("NOTIFY_FINANCE", "REQUEST_APPROVAL"),
            "end", Set.of("END")
    );

    private static void visit(String id, Map<String, Map<String, String>> transitions, Set<String> visited, Set<String> stack) {
        if (stack.contains(id)) throw invalid("Fluxos não podem conter ciclos.");
        if (!visited.add(id)) return;
        stack.add(id);
        for (String next : transitions.getOrDefault(id, Map.of()).values()) visit(next, transitions, visited, stack);
        stack.remove(id);
    }

    private static boolean coordinate(Double value) {
        return value == null || Double.isFinite(value) && Math.abs(value) <= 100000;
    }

    private static ApiError invalid(String detail) {
        return ApiError.invalid(detail);
    }

    Plan plan(boolean publish) {
        if (nodes == null || edges == null || nodes.size() > 32 || edges.size() > 64) {
            throw invalid("Use até 32 nós e 64 conexões.");
        }
        Map<String, Node> byId = new LinkedHashMap<>();
        List<Node> triggers = new ArrayList<>();
        for (Node node : nodes) {
            if (node == null || node.id == null || !node.id.matches("[A-Za-z0-9_-]{1,64}")
                    || node.type == null || node.kind == null || !TYPES.getOrDefault(node.type, Set.of()).contains(node.kind)
                    || byId.putIfAbsent(node.id, node) != null || !coordinate(node.x) || !coordinate(node.y)) {
                throw invalid("Nó inválido ou duplicado.");
            }
            if (node.type.equals("trigger")) triggers.add(node);
            if (node.days != null && (node.days < 0 || node.days > 90) || publish && node.kind.equals("PAYABLE_DUE") && node.days == null) {
                throw invalid("Informe de 0 a 90 dias para vencimento.");
            }
            if (node.amount != null && (node.amount.signum() < 0 || node.amount.scale() > 4
                    || node.amount.precision() - node.amount.scale() > 15)
                    || publish && node.kind.equals("AMOUNT_AT_LEAST") && node.amount == null) {
                throw invalid("Informe um valor monetário válido.");
            }
        }
        Map<String, Map<String, String>> transitions = new HashMap<>();
        for (Edge edge : edges) {
            if (edge == null || !byId.containsKey(edge.source) || !byId.containsKey(edge.target)) {
                throw invalid("Conexão aponta para um nó inexistente.");
            }
            Node source = byId.get(edge.source);
            Node target = byId.get(edge.target);
            String branch = edge.branch == null ? "" : edge.branch;
            if (source.type.equals("end") || target.type.equals("trigger") ||
                    (source.type.equals("condition") ? !branch.equals("YES") && !branch.equals("NO") : !branch.isEmpty())) {
                throw invalid("Conexão incompatível com os tipos de nó.");
            }
            if (transitions.computeIfAbsent(source.id, ignored -> new HashMap<>()).putIfAbsent(branch, target.id) != null) {
                throw invalid("Cada saída pode ter uma única conexão.");
            }
        }
        Set<String> visited = new HashSet<>();
        for (String id : byId.keySet()) visit(id, transitions, visited, new HashSet<>());
        Node trigger = triggers.size() == 1 ? triggers.getFirst() : null;
        if (publish) {
            if (trigger == null) throw invalid("Publique com exatamente um gatilho.");
            visited.clear();
            visit(trigger.id, transitions, visited, new HashSet<>());
            if (visited.size() != byId.size()) throw invalid("Conecte todos os nós ao gatilho.");
            for (Node node : byId.values()) {
                int expected = switch (node.type) {
                    case "condition" -> 2;
                    case "end" -> 0;
                    default -> 1;
                };
                if (transitions.getOrDefault(node.id, Map.of()).size() != expected) {
                    throw invalid("Complete todas as saídas até um nó final.");
                }
            }
            if (nodes.stream().noneMatch(node -> node.type.equals("action")))
                throw invalid("Inclua pelo menos uma ação.");
        }
        return new Plan(trigger, byId, transitions);
    }

    record Node(String id, String type, String kind, Integer days, BigDecimal amount, Double x, Double y) {
    }

    record Edge(String source, String target, String branch) {
    }

    record Plan(Node trigger, Map<String, Node> nodes, Map<String, Map<String, String>> transitions) {
        Set<String> actions(BigDecimal amount, boolean open) {
            Set<String> result = new LinkedHashSet<>();
            for (Node current = trigger; current != null; ) {
                if (current.type.equals("end")) break;
                if (current.type.equals("action")) result.add(current.kind);
                String branch = "";
                if (current.type.equals("condition")) {
                    boolean matched = current.kind.equals("IS_OPEN") ? open : amount.compareTo(current.amount) >= 0;
                    branch = matched ? "YES" : "NO";
                }
                current = nodes.get(transitions.get(current.id).get(branch));
            }
            return result;
        }
    }
}
