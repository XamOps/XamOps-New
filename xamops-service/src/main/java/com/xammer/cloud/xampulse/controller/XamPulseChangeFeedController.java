package com.xammer.cloud.xampulse.controller;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.dto.XpChangeFeedItem;
import com.xammer.cloud.xampulse.service.change.ChangeFeedService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import java.time.Instant;
import java.util.List;
/** The Overview "What changed" feed: stored deploys and configuration changes plus host changes, newest first. */
@RestController("xpChangeFeedController")
@RequestMapping("/api/xamops/xampulse")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class XamPulseChangeFeedController {
    private final ChangeFeedService feed;
    public XamPulseChangeFeedController(ChangeFeedService feed) {
        this.feed = feed;
    }
    @GetMapping("/changes/feed")
    @PreAuthorize(XamPulseRoles.VIEWER)
    public List<XpChangeFeedItem> feed(@AuthenticationPrincipal ClientUserDetails user,
                                       @RequestParam List<Long> accountIds,
                                       @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                       @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to) {
        return feed.feed(user, accountIds, from, to);
    }
}
