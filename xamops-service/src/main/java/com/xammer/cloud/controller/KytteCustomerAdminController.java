package com.xammer.cloud.controller;

import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.service.kytte.KytteCustomerService;
import com.xammer.cloud.service.kytte.KytteEndpointMissingException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * BillOps admin > AIOps Admin: onboarding Kytte Agent Observability customers from XamOps (customers, agent
 * keys, Kytte group, SDK setup). The only route in XamOps that writes to Kytte: it issues and revokes agent keys
 * with Xammer's Kytte organisation key, which stays on the server.
 *
 * <p>Super admins and BillOps admins only, and never in a Login-As session or a demo account
 * ({@link com.xammer.cloud.security.AutoSpottingAdminAccess}). The Agent Observability read proxy
 * ({@link KytteController}) is a separate route with its own, wider, read-only access.
 */
@RestController
@RequestMapping("/api/xamops/kytte-admin")
@PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN', 'ROLE_BILLOPS_ADMIN') and @autoSpottingAdminAccess.permits(authentication)")
public class KytteCustomerAdminController {

    public record KeyRequest(String name, String agentName) {
    }

    public record LinkKeyRequest(String kytteKeyId, String agentName) {
    }

    public record GroupIdRequest(String kytteGroupId) {
    }

    public record InviteRequest(String email) {
    }

    private final KytteCustomerService service;

    public KytteCustomerAdminController(KytteCustomerService service) {
        this.service = service;
    }

    @GetMapping("/customers")
    public Map<String, Object> overview() {
        return service.overview();
    }

    @GetMapping("/customers/{id}")
    public Map<String, Object> customer(@PathVariable long id) {
        return service.customer(id);
    }

    @PostMapping("/customers")
    public ResponseEntity<Map<String, Object>> create(@RequestBody KytteCustomerService.CustomerInput body,
                                                      Authentication auth) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.create(body, userId(auth)));
    }

    @PatchMapping("/customers/{id}")
    public Map<String, Object> update(@PathVariable long id, @RequestBody KytteCustomerService.CustomerInput body,
                                      Authentication auth) {
        return service.update(id, body, userId(auth));
    }

    @DeleteMapping("/customers/{id}")
    public ResponseEntity<Void> delete(@PathVariable long id, Authentication auth) {
        service.delete(id, userId(auth));
        return ResponseEntity.noContent().build();
    }

    /** Issues a Kytte agent key. The answer holds the key once; it is not stored and cannot be shown again. */
    @PostMapping("/customers/{id}/keys")
    public ResponseEntity<Map<String, Object>> createKey(@PathVariable long id, @RequestBody KeyRequest body,
                                                         Authentication auth) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .header("Cache-Control", "no-store")
                .body(service.createKey(id, body.name(), body.agentName(), userId(auth)));
    }

    @DeleteMapping("/customers/{id}/keys/{keyId}")
    public ResponseEntity<Void> revokeKey(@PathVariable long id, @PathVariable long keyId, Authentication auth) {
        service.revokeKey(id, keyId, userId(auth));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/customers/{id}/keys/link")
    public Map<String, Object> linkKey(@PathVariable long id, @RequestBody LinkKeyRequest body, Authentication auth) {
        return service.linkKey(id, body.kytteKeyId(), body.agentName(), userId(auth));
    }

    @PostMapping("/customers/{id}/group")
    public Map<String, Object> createGroup(@PathVariable long id, Authentication auth) {
        return service.createGroup(id, userId(auth));
    }

    @PutMapping("/customers/{id}/group")
    public Map<String, Object> setGroupId(@PathVariable long id, @RequestBody GroupIdRequest body, Authentication auth) {
        return service.setGroupId(id, body.kytteGroupId(), userId(auth));
    }

    @PostMapping("/customers/{id}/members")
    public ResponseEntity<Void> invite(@PathVariable long id, @RequestBody InviteRequest body, Authentication auth) {
        service.inviteMember(id, body.email(), userId(auth));
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(KytteEndpointMissingException.class)
    public ResponseEntity<Map<String, Object>> waiting(KytteEndpointMissingException e) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", "waiting_on_kytte");
        body.put("message", e.getMessage());
        body.put("endpoint", e.endpoint());
        return ResponseEntity.status(HttpStatus.NOT_IMPLEMENTED).body(body);
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, Object>> refused(ResponseStatusException e) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", e.getStatusCode().value());
        body.put("message", e.getReason());
        return ResponseEntity.status(e.getStatusCode()).body(body);
    }

    private static Long userId(Authentication auth) {
        return auth != null && auth.getPrincipal() instanceof ClientUserDetails u ? u.getId() : null;
    }
}
