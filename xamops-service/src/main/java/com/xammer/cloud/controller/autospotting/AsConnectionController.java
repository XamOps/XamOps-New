package com.xammer.cloud.controller.autospotting;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.autospotting.v2.AsConnectionDto;
import com.xammer.cloud.dto.autospotting.v2.AsDisconnectRequest;
import com.xammer.cloud.dto.autospotting.v2.AsQuickCreateDto;
import com.xammer.cloud.dto.autospotting.v2.AsUpdateGuideDto;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.service.autospotting.aws.connection.AsConnectionService;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The AutoSpotting-only connection of an AWS account (design 5.9). Every method starts with
 * {@code requireAccess}; the service then applies the connection authorization. No endpoint takes an AWS account id,
 * role ARN, stack id or region from the client. Under {@code /api/autospotting/v2}, so the intent filter (CSRF header
 * and origin) covers it.
 */
@RestController
@RequestMapping("/api/autospotting/v2")
public class AsConnectionController {
    private final CloudAccountAccessService accountAccessService;
    private final AsConnectionService service;

    public AsConnectionController(CloudAccountAccessService accountAccessService, AsConnectionService service) {
        this.accountAccessService = accountAccessService;
        this.service = service;
    }

    @GetMapping("/accounts/{accountId}/as-connection")
    public ResponseEntity<AsConnectionDto> describe(@PathVariable Long accountId,
                                                    @AuthenticationPrincipal ClientUserDetails user) {
        CloudAccount account = accountAccessService.requireAccess(user, accountId);
        return noStore(service.describe(account, user));
    }

    @PostMapping("/accounts/{accountId}/as-connection/quick-create")
    public ResponseEntity<AsQuickCreateDto> quickCreate(@PathVariable Long accountId,
                                                        @AuthenticationPrincipal ClientUserDetails user) {
        CloudAccount account = accountAccessService.requireAccess(user, accountId);
        return noStore(service.createQuickCreate(account, user));
    }

    @PostMapping("/accounts/{accountId}/as-connection/rotate")
    public ResponseEntity<AsQuickCreateDto> rotate(@PathVariable Long accountId,
                                                   @AuthenticationPrincipal ClientUserDetails user) {
        CloudAccount account = accountAccessService.requireAccess(user, accountId);
        return noStore(service.rotate(account, user));
    }

    @PostMapping("/accounts/{accountId}/as-connection/verify")
    public ResponseEntity<AsConnectionDto> verify(@PathVariable Long accountId,
                                                  @AuthenticationPrincipal ClientUserDetails user) {
        CloudAccount account = accountAccessService.requireAccess(user, accountId);
        return noStore(service.verify(account, user));
    }

    @PostMapping("/accounts/{accountId}/as-connection/disconnect")
    public ResponseEntity<AsConnectionDto> disconnect(@PathVariable Long accountId,
                                                      @RequestBody(required = false) AsDisconnectRequest body,
                                                      @AuthenticationPrincipal ClientUserDetails user) {
        CloudAccount account = accountAccessService.requireAccess(user, accountId);
        return noStore(service.disconnect(account, user, body == null ? null : body.reason(),
                body != null && body.confirmRoleMissing()));
    }

    @GetMapping("/accounts/{accountId}/as-connection/update-guide")
    public ResponseEntity<AsUpdateGuideDto> updateGuide(@PathVariable Long accountId,
                                                        @AuthenticationPrincipal ClientUserDetails user) {
        CloudAccount account = accountAccessService.requireAccess(user, accountId);
        return noStore(service.updateGuide(account, user));
    }

    /** 409 {@code AS_ONLY_GROUPS_MANAGED} with the lists the disconnect dialog shows (the deletion guard's shape). */
    @ExceptionHandler(AsConnectionService.GroupsManagedException.class)
    public ResponseEntity<Map<String, Object>> groupsManaged(AsConnectionService.GroupsManagedException ex) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", ex.getCode());
        body.put("detail", ex.getMessage());
        body.put("blocking", ex.check().blocking());
        body.put("stillConverted", ex.check().stillConverted());
        body.put("revertAllPath", ex.check().revertAllPath());
        return ResponseEntity.status(HttpStatus.CONFLICT).cacheControl(CacheControl.noStore()).body(body);
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
