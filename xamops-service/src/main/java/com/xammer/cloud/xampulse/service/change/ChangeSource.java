package com.xammer.cloud.xampulse.service.change;
import com.xammer.cloud.xampulse.dto.ChangeEvent;
import java.time.Instant;
import java.util.List;
/**
 * A provider that is asked for one stored account's changes on demand (AWS CloudTrail today), as opposed to changes
 * pushed into xp_changes. Cloud-neutral: implementations live in the provider adapters and return {@link ChangeEvent}s.
 *
 * <p>Rules every implementation keeps: it reads only the given account (through that account's own credentials),
 * every change it returns carries that account id, and provider errors never throw. They come back as
 * {@link Read#missing()}, a short reason without the provider's error text.
 */
public interface ChangeSource {
    /** The provider as people say it in a note: "AWS". */
    String label();
    /**
     * The account's changes in [from, to] in the given regions (an implementation may cap them).
     *
     * @return the changes read, and why some or all could not be read (null when the window was read in full or the
     * account is not one of this provider's)
     */
    Read changes(Long accountId, List<String> regions, Instant from, Instant to);
    record Read(List<ChangeEvent> changes, String missing) {
        public Read {
            changes = changes == null ? List.of() : List.copyOf(changes);
        }
    }
}
