package com.xammer.cloud.xampulse.controller;

import jakarta.servlet.http.HttpServletRequest;

/** Small shared helpers for the XamPulse controllers. */
final class XamPulseControllerSupport {

    private XamPulseControllerSupport() {}

    static String ip(HttpServletRequest request) {
        String xff = request.getHeader("X-Forwarded-For");
        String ip = xff != null && !xff.isBlank() ? xff.split(",")[0].trim() : request.getRemoteAddr();
        return ip != null && ip.length() > 64 ? ip.substring(0, 64) : ip;
    }

    /** The admin behind an impersonated request, and whether the browser session is still the admin's own. */
    record Impersonation(Long actorUserId, boolean adminHoldsSession) {}

    /**
     * Who is behind the current request when it runs under impersonation, else null. Two ways in:
     * <ul>
     *   <li>a "Login As" link (ImpersonationJwtFilter): the signed token names the admin (-1 when the token predates
     *       that claim), and the session carries the impersonated user;</li>
     *   <li>"view as user" (ImpersonationFilter): the session stays the admin's and carries its id as a marker;
     *       impersonation without that marker is refused.</li>
     * </ul>
     */
    static Impersonation impersonation(HttpServletRequest http) {
        if (com.xammer.cloud.config.multitenancy.ImpersonationContext.getImpersonatedUserId() == null) {
            return null;
        }
        if (http.getAttribute(com.xammer.cloud.config.multitenancy.ImpersonationJwtFilter.ATTR_ACTOR_USER_ID) instanceof Number fromToken) {
            return new Impersonation(fromToken.longValue(), false);
        }
        jakarta.servlet.http.HttpSession session = http.getSession(false);
        Object admin = session == null ? null : session.getAttribute("X-ORIGINAL-ADMIN-ID");
        if (!(admin instanceof Number n)) {
            throw com.xammer.cloud.xampulse.exception.XamPulseException.forbidden("This action is not available for this session.");
        }
        return new Impersonation(n.longValue(), true);
    }

    /** The real admin's id when the current request runs under impersonation, else null (see {@link #impersonation}). */
    static Long impersonationActor(HttpServletRequest http) {
        Impersonation i = impersonation(http);
        return i == null ? null : i.actorUserId();
    }
}
