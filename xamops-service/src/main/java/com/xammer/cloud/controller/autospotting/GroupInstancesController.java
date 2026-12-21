package com.xammer.cloud.controller.autospotting;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.autospotting.v2.GroupInstancesDto;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.service.autospotting.aws.AwsGroupInstancesReader;
import com.xammer.cloud.service.autospotting.core.AutoSpottingApiException;
import com.xammer.cloud.service.autospotting.obs.AutoSpottingMdc;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * {@code GET /api/autospotting/v2/accounts/{accountId}/groups/instances?groupKey=<region>/<asgName>}: the
 * instances of one AWS Auto Scaling group with Spot or On-Demand per instance. Read only. Keyed by the group key,
 * not the row id, so it works for groups with no row yet (unmanaged, ineligible). The literal {@code instances}
 * segment wins over {@code /groups/{groupId}}. The account is resolved through
 * {@link CloudAccountAccessService#requireAccess} first; the reader uses only this account's role.
 * Google Cloud groups are not served (409 AS_INSTANCES_NOT_SUPPORTED): the MIG reader has no cheap, exact
 * per-instance Spot flag.
 */
@RestController
@RequestMapping("/api/autospotting/v2")
public class GroupInstancesController {

    private static final Pattern REGION = Pattern.compile("^[a-z]{2}(-[a-z]+)+-\\d$");
    private static final int MAX_NAME = 255;

    private final CloudAccountAccessService accountAccessService;
    private final AwsGroupInstancesReader reader;

    public GroupInstancesController(CloudAccountAccessService accountAccessService, AwsGroupInstancesReader reader) {
        this.accountAccessService = accountAccessService;
        this.reader = reader;
    }

    @GetMapping("/accounts/{accountId}/groups/instances")
    public ResponseEntity<GroupInstancesDto> instances(@PathVariable Long accountId,
                                                       @RequestParam String groupKey,
                                                       @RequestHeader(value = "Cache-Control", required = false) String cacheControl,
                                                       @AuthenticationPrincipal ClientUserDetails user) {
        CloudAccount account = accountAccessService.requireAccess(user, accountId);
        try (AutoSpottingMdc.Scope ignored = AutoSpottingMdc.builder().cloudAccountId(account.getId()).open()) {
            if ("GCP".equalsIgnoreCase(account.getProvider())) {
                throw new AutoSpottingApiException(HttpStatus.CONFLICT, "AS_INSTANCES_NOT_SUPPORTED",
                        "Instances are not shown for Google Cloud groups yet.");
            }
            if (account.getProvider() != null && !"AWS".equalsIgnoreCase(account.getProvider())) {
                throw new AutoSpottingApiException(HttpStatus.CONFLICT, "AS_PROVIDER_NOT_READY",
                        "AutoSpotting groups are not available for this cloud yet.");
            }
            if (!validKey(groupKey)) {
                throw new AutoSpottingApiException(HttpStatus.BAD_REQUEST, "CHECK_FAILED",
                        "The group key must be <region>/<group name>.");
            }
            boolean refresh = cacheControl != null && cacheControl.toLowerCase(Locale.ROOT).contains("no-cache");
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(reader.read(account, groupKey, refresh));
        }
    }

    static boolean validKey(String key) {
        if (key == null) {
            return false;
        }
        int slash = key.indexOf('/');
        if (slash <= 0) {
            return false;
        }
        String region = key.substring(0, slash);
        String name = key.substring(slash + 1);
        if (!REGION.matcher(region).matches() || name.isEmpty() || name.length() > MAX_NAME) {
            return false;
        }
        for (int i = 0; i < name.length(); i++) {
            if (Character.isISOControl(name.charAt(i))) {
                return false;
            }
        }
        return true;
    }
}
