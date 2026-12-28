/**
 * CMP-14: the Sync Monitor's only way to the ops-api (FR-37, ADR-0010).
 *
 * Every call is checked against the route table of docs/11 §3 and the caller's custom permission before the callout,
 * so a user is refused here, with no callout, when the route needs a higher role. The call then goes through the
 * SyncBridge_OpsApi Named Credential, whose External Credential signs a two-minute JWT for the principal the user's
 * permission set grants. The hub checks the role again; this class only asserts the actor (User ID and username).
 */
public with sharing class SyncMonitorController {

    @TestVisible
    static final String ENDPOINT = 'callout:SyncBridge_OpsApi';
    @TestVisible
    static final Integer TIMEOUT_MS = 10000; // CMP-14: callout timeout 10 s

    /** Ordered from least to most; a route names the least role that may call it. */
    public enum Role { VIEWER, OPERATOR, ADMIN }

    static final Pattern SAFE_PATH = Pattern.compile('/[A-Za-z0-9_./:-]*(\\?[A-Za-z0-9_.:%=&+-]*)?');
    static final Pattern KEY = Pattern.compile('[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}');
    static final String SEGMENT = '[^/?]+';

    /** docs/11 §3: method, path pattern, least role, whether `?dryRun=true` is offered (§2.10). */
    @TestVisible
    static final List<Route> ROUTES = new List<Route>{
        new Route('GET', '/status', Role.VIEWER, false),
        new Route('GET', '/listener/channels', Role.VIEWER, false),
        new Route('POST', '/backfills', Role.OPERATOR, false),
        new Route('GET', '/backfills/' + SEGMENT, Role.VIEWER, false),
        new Route('GET', '/sync-records', Role.VIEWER, false),
        new Route('GET', '/sync-records/' + SEGMENT, Role.VIEWER, false),
        new Route('POST', '/sync-records/' + SEGMENT + '/resync', Role.OPERATOR, true),
        new Route('GET', '/sync-records/' + SEGMENT + '/timeline', Role.VIEWER, false),
        new Route('GET', '/inbox-events', Role.VIEWER, false),
        new Route('POST', '/inbox-events/' + SEGMENT + '/retry', Role.OPERATOR, true),
        new Route('POST', '/inbox-events/' + SEGMENT + '/skip', Role.OPERATOR, true),
        new Route('GET', '/sagas', Role.VIEWER, false),
        new Route('GET', '/sagas/' + SEGMENT, Role.VIEWER, false),
        new Route('POST', '/sagas/' + SEGMENT + '/retry', Role.OPERATOR, true),
        new Route('POST', '/sagas/' + SEGMENT + '/compensation', Role.OPERATOR, true),
        new Route('GET', '/dlq-messages', Role.VIEWER, false),
        new Route('GET', '/dlq-messages/' + SEGMENT, Role.VIEWER, false),
        new Route('POST', '/dlq-messages/' + SEGMENT + '/replay', Role.OPERATOR, true),
        new Route('POST', '/dlq-messages/' + SEGMENT + '/discard', Role.ADMIN, true),
        new Route('GET', '/flows', Role.VIEWER, false),
        new Route('PUT', '/flows/' + SEGMENT + '/state', Role.OPERATOR, false),
        new Route('GET', '/conflicts', Role.VIEWER, false),
        new Route('GET', '/conflicts/' + SEGMENT, Role.VIEWER, false),
        new Route('POST', '/conflicts/' + SEGMENT + '/resolution', Role.OPERATOR, true),
        new Route('GET', '/field-policies', Role.VIEWER, false),
        new Route('PUT', '/field-policies/' + SEGMENT + '/' + SEGMENT, Role.ADMIN, false),
        new Route('POST', '/reconciliation-runs', Role.OPERATOR, false),
        new Route('GET', '/reconciliation-runs', Role.VIEWER, false),
        new Route('GET', '/reconciliation-runs/' + SEGMENT, Role.VIEWER, false),
        new Route('GET', '/reconciliation-runs/' + SEGMENT + '/diffs', Role.VIEWER, false),
        new Route('POST', '/reconciliation-diffs/' + SEGMENT + '/repair', Role.OPERATOR, true),
        new Route('POST', '/reconciliation-diffs/' + SEGMENT + '/dismissal', Role.OPERATOR, false),
        new Route('GET', '/governor', Role.VIEWER, false),
        new Route('GET', '/traces/' + SEGMENT, Role.VIEWER, false),
        new Route('GET', '/audit-events', Role.OPERATOR, false),
        new Route('PUT', '/governor/share', Role.ADMIN, false)
    };

    @TestVisible
    class Route {
        final String method;
        final Pattern path;
        final Role least;
        final Boolean dryRun;

        Route(String method, String regex, Role least, Boolean dryRun) {
            this.method = method;
            this.path = Pattern.compile(regex);
            this.least = least;
            this.dryRun = dryRun;
        }

        Boolean matches(String method, String path) {
            return this.method.equals(method) && this.path.matcher(path).matches();
        }
    }

    /** What the console may show: the role decides which actions appear (FR-37). */
    public class Access {
        @AuraEnabled public String role;
        @AuraEnabled public Boolean canOperate;
        @AuraEnabled public Boolean canAdmin;
    }

    /** A 2xx answer of the ops-api; anything else is thrown as an AuraHandledException with the problem detail. */
    public class Result {
        @AuraEnabled public Integer status;
        @AuraEnabled public String body;
        @AuraEnabled public Boolean masked;
        @AuraEnabled public String correlationId;
    }

    @AuraEnabled
    public static Access access() {
        Role r = currentRole();
        if (r == null) {
            throw error('You do not have access to the Sync Monitor. Ask an admin for a SyncBridge Monitor permission set.');
        }
        Access a = new Access();
        a.role = r.name();
        a.canOperate = r.ordinal() >= Role.OPERATOR.ordinal();
        a.canAdmin = r == Role.ADMIN;
        return a;
    }

    /** A GET of docs/11 §3, e.g. {@code /dlq-messages?status=NEW}. */
    @AuraEnabled
    public static Result read(String path) {
        return call('GET', path, null, null, false);
    }

    /** A dry run (FR-44): same role check, no reason and no Idempotency-Key; the hub writes nothing. */
    @AuraEnabled
    public static Result preview(String method, String path, String body) {
        String query = path != null && path.contains('?') ? '&dryRun=true' : '?dryRun=true';
        return call(method, path + query, body, null, true);
    }

    /**
     * A mutation: the reason (10–500 characters, trimmed) is added to the body; the Idempotency-Key is generated by
     * the component once per click, so a retried click repeats the same request (docs/06 §8).
     */
    @AuraEnabled
    public static Result mutate(String method, String path, String body, String reason, String idempotencyKey) {
        String trimmed = reason == null ? '' : reason.trim();
        if (trimmed.length() < 10 || trimmed.length() > 500) {
            throw error('A reason of 10 to 500 characters is required.');
        }
        if (idempotencyKey == null || !KEY.matcher(idempotencyKey).matches()) {
            throw error('The request has no valid Idempotency-Key.');
        }
        Map<String, Object> payload = String.isBlank(body)
                ? new Map<String, Object>()
                : (Map<String, Object>) JSON.deserializeUntyped(body);
        payload.put('reason', trimmed);
        return call(method, path, JSON.serialize(payload), idempotencyKey, false);
    }

    static Result call(String method, String path, String body, String idempotencyKey, Boolean dryRun) {
        if (method == null || path == null || !SAFE_PATH.matcher(path).matches() || path.contains('..')) {
            throw error('Unknown Sync Monitor request.');
        }
        Route route = find(method, path.substringBefore('?'));
        if (route == null || (dryRun && !route.dryRun)) {
            throw error('Unknown Sync Monitor request.');
        }
        Role role = currentRole();
        if (role == null || role.ordinal() < route.least.ordinal()) {
            throw error('Your Sync Monitor role does not allow this action.');
        }
        String correlationId = UUID.randomUUID().toString();
        HttpRequest req = new HttpRequest();
        req.setEndpoint(ENDPOINT + path);
        req.setMethod(method);
        req.setTimeout(TIMEOUT_MS);
        req.setHeader('Accept', 'application/json');
        req.setHeader('X-Correlation-Id', correlationId);
        req.setHeader('X-SB-Actor-Id', UserInfo.getUserId());
        req.setHeader('X-SB-Actor-Name', UserInfo.getUserName());
        if (!'GET'.equals(method)) {
            req.setHeader('Content-Type', 'application/json');
            req.setBody(String.isBlank(body) ? '{}' : body);
        }
        if (idempotencyKey != null) {
            req.setHeader('Idempotency-Key', idempotencyKey);
        }
        HttpResponse res;
        try {
            res = new Http().send(req);
        } catch (CalloutException e) {
            throw error('SyncBridge is unreachable: ' + e.getMessage());
        }
        Result out = new Result();
        out.status = res.getStatusCode();
        out.body = res.getBody();
        out.masked = 'true'.equals(res.getHeader('X-SB-Masked'));
        out.correlationId = correlationId;
        if (out.status < 200 || out.status >= 300) {
            throw error(problem(out));
        }
        return out;
    }

    static Route find(String method, String path) {
        for (Route r : ROUTES) {
            if (r.matches(method, path)) {
                return r;
            }
        }
        return null;
    }

    /** ADR-0010: the principal with the lowest sequence wins, so admin before operator before viewer. */
    @TestVisible
    static Role currentRole() {
        if (FeatureManagement.checkPermission('SyncBridge_Admin')) {
            return Role.ADMIN;
        }
        if (FeatureManagement.checkPermission('SyncBridge_Operator')) {
            return Role.OPERATOR;
        }
        if (FeatureManagement.checkPermission('SyncBridge_Viewer')) {
            return Role.VIEWER;
        }
        return null;
    }

    /** RFC 9457 problem → "detail (code)"; the code lets the component react (e.g. conflict-changed). */
    @TestVisible
    static String problem(Result r) {
        try {
            Map<String, Object> p = (Map<String, Object>) JSON.deserializeUntyped(r.body);
            Object detail = p.get('detail');
            Object code = p.get('code');
            if (detail != null) {
                return String.valueOf(detail) + (code == null ? '' : ' (' + String.valueOf(code) + ')');
            }
        } catch (Exception e) {
            // not a problem document: fall through to the status line
        }
        return 'SyncBridge answered HTTP ' + r.status + '.';
    }

    static AuraHandledException error(String message) {
        AuraHandledException e = new AuraHandledException(message);
        e.setMessage(message);
        return e;
    }
}
