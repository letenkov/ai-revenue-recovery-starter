package recovery;

record Identity(String tenant, String actor, Role role) {
    enum Role { ADMIN, CONTROLLER, ANALYST, AUDITOR }

    Identity {
        if (tenant == null || tenant.isBlank() || actor == null || actor.isBlank() || role == null)
            throw new SecurityException("IDENTITY_REQUIRED");
    }

    void require(Role allowed) {
        if (role != allowed) throw new SecurityException("FORBIDDEN");
    }
}
