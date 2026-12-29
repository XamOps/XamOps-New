package com.xammer.cloud.xampulse.service.alert;

import java.time.Instant;
import java.util.Optional;

/**
 * The "Recent change: ..." line for a FIRED chat alert: the account's top stored change before the first alert, when
 * it ranks high enough. The account is the routed alert's own; an implementation never reads another account.
 */
public interface RecentChangeLookup {

    Optional<String> lineFor(Long accountId, String instanceId, Instant firstAlertAt);
}
