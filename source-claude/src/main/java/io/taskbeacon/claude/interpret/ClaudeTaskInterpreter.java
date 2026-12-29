package io.taskbeacon.claude.interpret;

import io.taskbeacon.claude.signal.ClaudeRawSignal;
import io.taskbeacon.core.model.*;
import io.taskbeacon.core.stall.DefaultStallDetector;

import java.nio.file.Path;
import java.util.*;

public final class ClaudeTaskInterpreter {
    private final Map<String, RunCursor> runs = new HashMap<>();
    private final Set<String> activeAgents = new HashSet<>();
    private final Map<String, String> sessionWorkspaces = new HashMap<>();
    /** Tool calls started but not yet answered, per task; parallel calls each count. */
    private final Map<TaskKey, Integer> pendingTools = new HashMap<>();
    /** Sessions with activity outside any known turn, tracked under the session's own key. */
    private final Set<String> activityOutsideTurn = new HashSet<>();
    private record RunCursor(int generation, boolean active) { }

    public synchronized List<TaskEvent> interpret(ClaudeRawSignal signal) {
        if (signal.sessionId() == null || signal.sessionId().isBlank()) return List.of();
        if (signal.workspace() != null && !signal.workspace().isBlank()) {
            sessionWorkspaces.put(signal.sessionId(), signal.workspace());
        }
        String workspace = signal.workspace();
        if (workspace == null || workspace.isBlank()) {
            workspace = sessionWorkspaces.get(signal.sessionId());
        }
        RunCursor cursor = runs.getOrDefault(signal.sessionId(), new RunCursor(0, false));
        boolean starts = signal.signalType().equals("user_prompt");
        boolean terminal = signal.signalType().equals("turn_completed")
                || signal.signalType().equals("turn_cancelled");
        boolean subagent = signal.agentId() != null && !signal.agentId().isBlank();
        String agentRun = subagent ? signal.sessionId() + ":" + signal.agentId() : "";
        boolean startsSubagent = subagent && !terminal
                && !signal.signalType().equals("session_quiet") && activeAgents.add(agentRun);
        if (terminal && !subagent && !cursor.active() && !activityOutsideTurn.remove(signal.sessionId())) {
            return List.of(); // nothing is open: a second end marker for a turn that already ended
        }
        List<TaskEvent> events = new ArrayList<>();
        if (starts && !subagent) {
            // Claude Code times every prompt as a new turn. One still open here never got an end marker (Esc before
            // the first reply, an API error, a killed terminal), so close it instead of adding to its time.
            if (cursor.active()) events.add(abandonedRun(signal, cursor.generation(), workspace));
            cursor = new RunCursor(cursor.generation() + 1, true);
            runs.put(signal.sessionId(), cursor);
        }
        TaskKey session = new TaskKey("claude", "session:" + signal.sessionId());
        TaskKey key = subagent
                ? new TaskKey("claude", "session:" + signal.sessionId() + ":subagent:" + signal.agentId())
                : cursor.active() ? new TaskKey("claude", "session:" + signal.sessionId() + ":run:" + cursor.generation())
                : session;
        if (key.equals(session) && !terminal && !signal.signalType().equals("session_quiet")) {
            activityOutsideTurn.add(signal.sessionId());
        }
        TaskRelation relation = key.equals(session) ? TaskRelation.root(TaskScope.SESSION, session)
                : subagent
                ? new TaskRelation(TaskScope.SUBTASK, session, session)
                : new TaskRelation(TaskScope.RUN, session, session);
        Map<String, Object> data = new HashMap<>();
        data.put("sourceDisplayName", "Claude Code");
        if (workspace != null && !workspace.isBlank()) data.put("workspace", workspace);
        EventType eventType;
        ProgressImpact impact = ProgressImpact.MEANINGFUL;
        String type = signal.signalType();
        String message = "";
        if (type.equals("user_prompt") || startsSubagent) {
            eventType = EventType.TASK_STARTED;
            data.put("activity", type.equals("tool_started") ? classifyTool(signal.toolName()) : Activity.THINKING);
        } else if (type.equals("turn_completed")) {
            eventType = EventType.TASK_SUCCEEDED;
        } else if (type.equals("turn_cancelled")) {
            eventType = EventType.TASK_CANCELLED;
        } else if (type.equals("session_quiet")) {
            eventType = EventType.CONDITION_CHANGED; data.put("condition", Condition.QUIET);
            impact = ProgressImpact.OBSERVATION_ONLY;
        } else if (type.equals("reasoning") || type.equals("assistant_message") || type.equals("tool_completed")) {
            eventType = EventType.ACTIVITY_CHANGED; data.put("activity", Activity.THINKING);
        } else if (type.equals("tool_started")) {
            eventType = EventType.ACTIVITY_CHANGED;
            data.put("activity", classifyTool(signal.toolName()));
            if (signal.toolName() != null && !signal.toolName().isBlank()) {
                data.put("activityLabel", signal.toolName());
                message = signal.toolName();
            }
        } else {
            eventType = EventType.TASK_HEARTBEAT; impact = ProgressImpact.OBSERVATION_ONLY;
        }
        int pending = pendingTools.getOrDefault(key, 0);
        if (type.equals("tool_started")) pending++;
        else if (type.equals("tool_completed")) pending = Math.max(0, pending - 1);
        else if (type.equals("user_prompt") || terminal) pending = 0;
        if (pending == 0) pendingTools.remove(key); else pendingTools.put(key, pending);
        if (!type.equals("session_quiet")) {
            data.put("attributes", Map.of(DefaultStallDetector.TOOL_IN_FLIGHT_ATTRIBUTE, pending > 0));
        }
        events.add(TaskEvent.of(key, relation, eventType, signal.observedAt(), signal.observationMode(),
                signal.evidenceQuality(), impact, projectName(workspace), message, data));
        if (terminal && signal.agentId() == null && cursor.active()) {
            runs.put(signal.sessionId(), new RunCursor(cursor.generation(), false));
        }
        if (terminal && subagent) activeAgents.remove(agentRun);
        return List.copyOf(events);
    }

    private TaskEvent abandonedRun(ClaudeRawSignal prompt, int generation, String workspace) {
        TaskKey session = new TaskKey("claude", "session:" + prompt.sessionId());
        TaskKey run = new TaskKey("claude", session.taskId() + ":run:" + generation);
        pendingTools.remove(run);
        return TaskEvent.of(run, new TaskRelation(TaskScope.RUN, session, session), EventType.TASK_CANCELLED,
                prompt.observedAt(), prompt.observationMode(), EvidenceQuality.HEURISTIC, ProgressImpact.MEANINGFUL,
                projectName(workspace), "", Map.of("sourceDisplayName", "Claude Code"));
    }

    private static Activity classifyTool(String name) {
        String tool = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (tool.equals("bash") || tool.contains("shell")) return Activity.EXECUTING_COMMAND;
        if (tool.equals("edit") || tool.equals("write") || tool.contains("notebookedit")) return Activity.EDITING_FILES;
        if (tool.equals("read")) return Activity.READING_FILES;
        if (tool.equals("glob") || tool.equals("grep") || tool.contains("search") || tool.contains("webfetch")) return Activity.SEARCHING;
        return Activity.CALLING_TOOL;
    }

    private static String projectName(String workspace) {
        if (workspace == null || workspace.isBlank()) return "";
        try {
            Path path = Path.of(workspace);
            Path file = path.getFileName();
            return file == null ? "" : file.toString();
        } catch (RuntimeException ignored) {
            return "";
        }
    }
}
