package com.xammer.cloud.xampulse.service.change;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.dto.ChangeEvent;
import com.xammer.cloud.xampulse.dto.XpChange;
import com.xammer.cloud.xampulse.dto.XpChangeFeedItem;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.service.insight.ChangeIntelligenceService;
import com.xammer.cloud.xampulse.service.platform.HostIds;
import com.xammer.cloud.xampulse.service.query.XamPulseAccessGuard;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
/**
 * The Overview "What changed" feed: stored deploys and configuration changes (xp_changes) merged with the changes seen
 * on hosts, for the accounts the user asked for, newest first. Every account is authorised before anything is read;
 * one inaccessible account fails the whole request. A store failure of one source (or of one account's host changes)
 * leaves the other rows in the feed.
 */
@Service("xpChangeFeedService")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class ChangeFeedService {
    /** Most rows the feed returns. */
    public static final int MAX_ITEMS = 200;
    /** Most stored changes read for one feed. */
    static final int MAX_EXTERNAL = 500;
    private static final Logger log = LoggerFactory.getLogger(ChangeFeedService.class);
    private final XamPulseAccessGuard guard;
    private final ChangeQueryService changeQuery;
    private final ChangeIntelligenceService changeIntelligence;
    public ChangeFeedService(XamPulseAccessGuard guard, ChangeQueryService changeQuery, ChangeIntelligenceService changeIntelligence) {
        this.guard = guard;
        this.changeQuery = changeQuery;
        this.changeIntelligence = changeIntelligence;
    }
    public List<XpChangeFeedItem> feed(ClientUserDetails user, List<Long> accountIds, Instant from, Instant to) {
        List<Long> ids = guard.requireAll(user, accountIds); // at most 20 accounts, every one accessible
        if (from == null || to == null || !to.isAfter(from)) {
            throw XamPulseException.invalid("'to' must be after 'from'.");
        }
        List<XpChangeFeedItem> out = new ArrayList<>();
        try {
            for (ChangeEvent c : changeQuery.changes(user, ids, from, to, MAX_EXTERNAL)) {
                out.add(external(c));
            }
        } catch (RuntimeException e) {
            rethrowIfRequestError(e);
            log.warn("XamPulse change feed: stored changes unavailable: {}", e.getClass().getSimpleName());
        }
        for (Long id : ids) {
            try {
                for (XpChange c : changeIntelligence.changes(user, id, null, from, to)) {
                    out.add(host(id, c));
                }
            } catch (RuntimeException e) {
                rethrowIfRequestError(e);
                log.warn("XamPulse change feed: host changes unavailable for one account: {}", e.getClass().getSimpleName());
            }
        }
        out.sort(Comparator.comparing(XpChangeFeedItem::ts, Comparator.nullsLast(Comparator.reverseOrder())));
        return out.size() > MAX_ITEMS ? List.copyOf(out.subList(0, MAX_ITEMS)) : out;
    }
    /** A bad request (range too wide, not found) is the caller's error and fails the feed; store failures do not. */
    private static void rethrowIfRequestError(RuntimeException e) {
        if (e instanceof XamPulseException x && x.getHttpStatus() < 500) {
            throw x;
        }
    }
    static XpChangeFeedItem external(ChangeEvent c) {
        String instance = c.resources().stream().filter(HostIds::isHost).findFirst().orElse(null);
        return new XpChangeFeedItem(c.ts(), c.accountId(), XpChangeFeedItem.EXTERNAL, c.category(), c.title(), instance,
                blankToNull(c.service()), blankToNull(c.version()), blankToNull(c.status()), blankToNull(c.source()),
                blankToNull(c.actor()), blankToNull(c.url()), c.changeId());
    }
    static XpChangeFeedItem host(Long accountId, XpChange c) {
        return new XpChangeFeedItem(c.ts(), accountId, XpChangeFeedItem.HOST, c.kind(), c.title(), c.instanceId(),
                null, null, null, c.source(), null, null, null);
    }
    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }
}
