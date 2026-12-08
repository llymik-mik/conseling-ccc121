import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.awt.Desktop;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.Executors;

/** Project entry point, API, and local web server. */
public class Main {
    private static final int PORT = 8080;
    private static final String APP_URL = "http://127.0.0.1:" + PORT + "/login.html";
    static final long DEADLINE_MS = 2 * 3600 * 1000L;          // form submission window (change here)
    static final ScheduleCalendar cal = new ScheduleCalendar();  // ARRAY
    static final AppointmentList appts = new AppointmentList();  // LINKED LIST
    static final List<Appointment> cancelled = new ArrayList<>();
    static final Map<String, Student> students = new HashMap<>();
    static final Map<String, WaitQueue> waitlists = new HashMap<>();  // QUEUE per slot
    static final Map<String, UndoStack> undo = new HashMap<>();       // STACK per student
    static String lastAlgo = "-";
    static int counter = 0;

    public static void main(String[] args) {
        try {
            startWebApp();
        } catch (IOException e) {
            throw new RuntimeException("Could not start the counseling app: " + e.getMessage(), e);
        }
    }

    private static void startWebApp() throws IOException {
        Path webRoot = Paths.get("web").toRealPath();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", PORT), 0);
        server.createContext("/api", Main::handleApi);
        server.createContext("/", exchange -> serveStatic(exchange, webRoot));
        server.setExecutor(Executors.newFixedThreadPool(8));
        server.start();
        System.out.println("Counseling app is running at " + APP_URL);
        openBrowser();
    }

    private static void openBrowser() {
        if (!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
            System.out.println("Open this address in your browser: " + APP_URL);
            return;
        }
        try {
            Desktop.getDesktop().browse(URI.create(APP_URL));
        } catch (IOException e) {
            System.err.println("Could not open the browser: " + e.getMessage());
            System.err.println("Open this address manually: " + APP_URL);
        }
    }

    private static void handleApi(HttpExchange exchange) throws IOException {
        try {
            if (!"POST".equals(exchange.getRequestMethod())) {
                send(exchange, 405, "application/json; charset=utf-8", "{\"error\":\"Use POST for API requests\"}".getBytes(StandardCharsets.UTF_8));
                return;
            }
            String requestPath = exchange.getRequestURI().getPath();
            if (!requestPath.startsWith("/api/")) {
                send(exchange, 404, "application/json; charset=utf-8", "{\"error\":\"Unknown API route\"}".getBytes(StandardCharsets.UTF_8));
                return;
            }
            Map<String, String> parameters = parseForm(exchange);
            sweep();
            String result = route(requestPath.substring(4), parameters);
            send(exchange, 200, "application/json; charset=utf-8", result.getBytes(StandardCharsets.UTF_8));
        } catch (RouteException e) {
            sendJsonError(exchange, 400, e.getMessage());
        } catch (RuntimeException e) {
            e.printStackTrace(System.err);
            sendJsonError(exchange, 500, "Internal server error");
        } finally {
            exchange.close();
        }
    }

    private static Map<String, String> parseForm(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        Map<String, String> parameters = new HashMap<>();
        for (String pair : body.split("&")) {
            if (pair.isEmpty()) continue;
            int separator = pair.indexOf('=');
            String key = separator < 0 ? pair : pair.substring(0, separator);
            String value = separator < 0 ? "" : pair.substring(separator + 1);
            parameters.put(URLDecoder.decode(key, StandardCharsets.UTF_8), URLDecoder.decode(value, StandardCharsets.UTF_8));
        }
        return parameters;
    }

    private static void serveStatic(HttpExchange exchange, Path webRoot) throws IOException {
        try {
            String method = exchange.getRequestMethod();
            if (!"GET".equals(method) && !"HEAD".equals(method)) {
                send(exchange, 405, "text/plain; charset=utf-8", "Method not allowed".getBytes(StandardCharsets.UTF_8));
                return;
            }
            String requestPath = exchange.getRequestURI().getPath();
            if ("/".equals(requestPath)) requestPath = "/login.html";
            Path file = webRoot.resolve(requestPath.substring(1)).normalize();
            if (!file.startsWith(webRoot) || !Files.isRegularFile(file)) {
                send(exchange, 404, "text/plain; charset=utf-8", "Not found".getBytes(StandardCharsets.UTF_8));
                return;
            }
            Path realFile = file.toRealPath();
            if (!realFile.startsWith(webRoot)) {
                send(exchange, 404, "text/plain; charset=utf-8", "Not found".getBytes(StandardCharsets.UTF_8));
                return;
            }
            byte[] content = Files.readAllBytes(realFile);
            exchange.getResponseHeaders().set("Content-Type", contentType(realFile));
            if ("HEAD".equals(method)) {
                exchange.sendResponseHeaders(200, -1);
                return;
            }
            send(exchange, 200, contentType(realFile), content);
        } finally {
            exchange.close();
        }
    }

    private static String contentType(Path file) {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".html")) return "text/html; charset=utf-8";
        if (name.endsWith(".css")) return "text/css; charset=utf-8";
        if (name.endsWith(".js")) return "application/javascript; charset=utf-8";
        if (name.endsWith(".png")) return "image/png";
        return "application/octet-stream";
    }

    private static void sendJsonError(HttpExchange exchange, int status, String message) throws IOException {
        String body = "{\"error\":\"" + esc(message) + "\"}";
        send(exchange, status, "application/json; charset=utf-8", body.getBytes(StandardCharsets.UTF_8));
    }

    private static void send(HttpExchange exchange, int status, String contentType, byte[] body) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream response = exchange.getResponseBody()) {
            response.write(body);
        }
    }

    // ---------- API routes ----------
    static String route(String path, Map<String, String> p) {
        switch (path) {
            case "/signup": {
                String id = g(p, "id");
                String name = g(p, "name");
                if (!id.matches("\\d{4}-\\d{4}")) throw err("ID number must follow Year-0000 (e.g. 2023-0001)");
                if (students.containsKey(id)) throw err("ID number is already registered");
                if (name.isEmpty() || name.equalsIgnoreCase("undefined") || g(p, "college").isEmpty() || g(p, "course").isEmpty() || g(p, "password").isEmpty())
                    throw err("Please fill in all fields");
                if (!g(p, "college").equals("CHS") && !g(p, "college").equals("CCS"))
                    throw err("Please choose CHS or CCS");
                students.put(id, new Student(id, name, g(p, "college"), g(p, "course"), hash(g(p, "password"))));
                return "{\"ok\":true}";
            }
            case "/login": {
                Student s = students.get(g(p, "id"));
                if (s == null || !s.pass.equals(hash(g(p, "password")))) throw err("Invalid ID number or password");
                return s.json();
            }
            case "/days": return cal.openDays();
            case "/slots": {                                   // retrieve slots of a day
                int d = num(p, "day"); int[] a = day(d);
                StringBuilder sb = new StringBuilder("[");
                for (int i = 0; i < a.length; i++) {
                    Appointment t = appts.findSlot(d, a[i]);
                    String st = t == null ? "free" : t.studentId.equals(g(p, "id")) ? "mine" : "taken";
                    sb.append(i > 0 ? "," : "").append("{\"min\":" + a[i] + ",\"state\":\"" + st + "\"}");
                }
                return sb.append("]").toString();
            }
            case "/find": {                                    // BINARY SEARCH for a time
                int d = num(p, "day"), m = num(p, "min");
                int i = ScheduleCalendar.binarySearch(day(d), m);
                lastAlgo = "Binary Search: " + (i < 0 ? "not found" : "found at index " + i) + " in " + ScheduleCalendar.steps + " step(s)";
                return "{\"index\":" + i + ",\"steps\":" + ScheduleCalendar.steps + "}";
            }
            case "/book": {                                    // INSERT
                Student s = need(p); int d = num(p, "day"), m = num(p, "min");
                checkFree(d, m);
                Appointment a = create(s, d, m, "Pending form", g(p, "reason"));
                stack(s.id).push(new UndoStack.Action("ADD", a));
                return a.json();
            }
            case "/reschedule": {                              // UPDATE
                Appointment a = mine(p); int d = num(p, "day"), m = num(p, "min");
                checkFree(d, m);
                stack(a.studentId).push(new UndoStack.Action("UPDATE", a));
                int od = a.day, om = a.min;
                a.day = d; a.min = m; a.status = "Pending form"; a.deadline = System.currentTimeMillis() + DEADLINE_MS;
                serveQueue(od, om);
                return a.json();
            }
            case "/received": {                                // UPDATE status (office side, demo)
                Appointment a = mine(p);
                stack(a.studentId).push(new UndoStack.Action("STATUS", a));
                a.status = "Confirmed";
                return a.json();
            }
            case "/cancel": {                                  // DELETE
                Appointment a = mine(p);
                stack(a.studentId).push(new UndoStack.Action("CANCEL", a));
                release(a, "By student");
                return "{\"ok\":true}";
            }
            case "/expire": { mine(p).deadline = 0; return "{\"ok\":true}"; }   // demo: deadline passed (sweep runs next call)
            case "/list": {                                    // RETRIEVE + SORT
                String id = g(p, "id"), tab = g(p, "tab");
                List<Appointment> l = new ArrayList<>();
                if (tab.equals("Cancelled")) { for (Appointment a : cancelled) if (a.studentId.equals(id)) l.add(a); }
                else if (!tab.equals("Past")) l = appts.toListFor(id);
                l = AppointmentList.insertionSort(l, !g(p, "sort").equals("desc"));
                lastAlgo = "Insertion Sort: " + l.size() + " item(s), " + AppointmentList.comparisons + " comparison(s)";
                StringBuilder sb = new StringBuilder("[");
                for (int i = 0; i < l.size(); i++) sb.append(i > 0 ? "," : "").append(l.get(i).json());
                return sb.append("]").toString();
            }
            case "/search": {                                  // LINEAR SEARCH by reference
                Appointment a = appts.findByRef(g(p, "ref").toUpperCase());
                lastAlgo = "Linear Search: " + (a == null ? "not found" : "found") + " after visiting " + AppointmentList.visited + " node(s)";
                if (a == null || !a.studentId.equals(g(p, "id"))) throw err("No appointment with that reference no.");
                return a.json();
            }
            case "/waitlist": {                                // ENQUEUE
                Student s = need(p); int d = num(p, "day"), m = num(p, "min");
                if (appts.findSlot(d, m) == null) throw err("Slot is free, book it directly");
                WaitQueue q = waitlists.computeIfAbsent(d + "-" + m, z -> new WaitQueue());
                if (q.contains(s.id)) throw err("You are already on this waitlist");
                q.enqueue(s.id);
                return "{\"position\":" + q.size + "}";
            }
            case "/undo": {                                    // STACK pop
                Student s = need(p); UndoStack st = stack(s.id); UndoStack.Action ac = st.pop();
                if (ac == null) throw err("Nothing to undo");
                try { undoAction(ac); } catch (RuntimeException e) { st.push(ac); throw e; }
                return "{\"type\":\"" + ac.type + "\"}";
            }
            case "/inspect": {                                 // show structures live
                StringBuilder sb = new StringBuilder("{\"list\":[");
                List<Appointment> l = appts.toList();
                for (int i = 0; i < l.size(); i++) {
                    Appointment a = l.get(i);
                    String visibleName = a.studentId.equals(g(p, "id")) ? a.studentName : "Other student";
                    sb.append(i > 0 ? "," : "")
                      .append("{\"ref\":\"").append(esc(a.ref))
                      .append("\",\"name\":\"").append(esc(visibleName))
                      .append("\",\"day\":").append(a.day).append("}");
                }
                sb.append("],\"queues\":[");
                boolean f = true;
                for (Map.Entry<String, WaitQueue> e : waitlists.entrySet())
                    if (!e.getValue().isEmpty()) { sb.append(f ? "" : ",").append("\"slot " + e.getKey() + ": " + e.getValue() + "\""); f = false; }
                sb.append("],\"stack\":[");
                List<String> t = stack(g(p, "id")).types();
                for (int i = 0; i < t.size(); i++) sb.append(i > 0 ? "," : "").append("\"" + t.get(i) + "\"");
                return sb.append("],\"algo\":\"" + lastAlgo + "\"}").toString();
            }
            default: throw err("Unknown route");
        }
    }

    // ---------- helpers ----------
    static Appointment create(Student s, int d, int m, String status, String reason) {
        Appointment a = new Appointment(String.format("APPT-%04d", ++counter), s, d, m, status, reason, System.currentTimeMillis() + DEADLINE_MS);
        appts.append(a); return a;
    }
    static void release(Appointment a, String why) {             // delete from list, then serve the queue
        appts.remove(a.ref); a.why = why; cancelled.add(a); serveQueue(a.day, a.min);
    }
    static void serveQueue(int d, int m) {                         // DEQUEUE first waiting student
        WaitQueue q = waitlists.get(d + "-" + m);
        while (q != null && !q.isEmpty()) {
            Student s = students.get(q.dequeue());
            if (s != null) { create(s, d, m, "Pending form", "(from waitlist)"); return; }
        }
    }
    static void sweep() {
        for (Appointment a : appts.toList())
            if (a.status.equals("Pending form") && System.currentTimeMillis() > a.deadline) release(a, "Form not submitted in time");
    }
    static void undoAction(UndoStack.Action ac) {
        Appointment s = ac.snap;
        switch (ac.type) {
            case "ADD": { Appointment a = appts.remove(s.ref); if (a != null) serveQueue(a.day, a.min); break; }
            case "CANCEL":
                if (appts.findSlot(s.day, s.min) != null) throw err("Slot was taken, cannot undo");
                cancelled.removeIf(c -> c.ref.equals(s.ref)); appts.append(s); break;
            default: {
                Appointment live = appts.findByRef(s.ref);
                if (live == null) throw err("Appointment no longer exists");
                if ((live.day != s.day || live.min != s.min) && appts.findSlot(s.day, s.min) != null) throw err("Old slot was taken");
                live.day = s.day; live.min = s.min; live.status = s.status; live.deadline = s.deadline;
            }
        }
    }
    static void checkFree(int d, int m) {
        if (ScheduleCalendar.binarySearch(day(d), m) < 0) throw err("Not an available slot");
        if (appts.findSlot(d, m) != null) throw err("Slot already taken");
    }
    static int[] day(int d) { int[] a = d >= 1 && d <= 31 ? cal.slots[d] : null; if (a == null) throw err("No schedule on that day"); return a; }
    static Student need(Map<String, String> p) { Student s = students.get(g(p, "id")); if (s == null) throw err("Not logged in"); return s; }
    static Appointment mine(Map<String, String> p) {
        Student s = need(p); Appointment a = appts.findByRef(g(p, "ref"));
        if (a == null || !a.studentId.equals(s.id)) throw err("Appointment not found"); return a;
    }
    static UndoStack stack(String id) { return undo.computeIfAbsent(id, z -> new UndoStack()); }
    static String g(Map<String, String> p, String k) { return p.getOrDefault(k, "").trim(); }
    static int num(Map<String, String> p, String k) { try { return Integer.parseInt(g(p, k)); } catch (Exception e) { throw err("Invalid " + k); } }
    static RouteException err(String m) { return new RouteException(m); }
    static final class RouteException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        RouteException(String message) { super(message); }
    }
    static String esc(String s) { return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\r", ""); }
    static String hash(String s) {
        try {
            StringBuilder sb = new StringBuilder();
            for (byte b : MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8))) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) { throw new RuntimeException(e); }
    }

}
