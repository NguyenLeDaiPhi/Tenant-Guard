ALTER TABLE tenant_service.tenant_memberships
    DROP CONSTRAINT tenant_memberships_role_check,
    ADD CONSTRAINT tenant_memberships_role_check
        CHECK (role IN ('OWNER', 'ADMIN', 'MANAGER', 'MEMBER', 'VIEWER'));

ALTER TABLE tenant_service.tenant_invitations
    DROP CONSTRAINT tenant_invitations_role_check,
    ADD CONSTRAINT tenant_invitations_role_check
        CHECK (role IN ('ADMIN', 'MANAGER', 'MEMBER', 'VIEWER'));
