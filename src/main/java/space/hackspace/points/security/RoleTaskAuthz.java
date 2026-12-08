package space.hackspace.points.security;

import java.util.EnumSet;
import java.util.Set;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;

import space.hackspace.points.domain.Task;

/** Default mode: permissions come from roles/groups/scopes in the token (see {@link ClaimsAuthorityMapper}). */
public class RoleTaskAuthz implements TaskAuthz {

    @Override
    public boolean canCreate(Authentication auth) {
        return global(auth).contains(Perm.MANAGE);
    }

    @Override
    public Set<Perm> permissionsOn(Authentication auth, Task task) {
        return global(auth);
    }

    static Set<Perm> global(Authentication auth) {
        Set<Perm> perms = EnumSet.noneOf(Perm.class);
        if (CurrentUser.of(auth) == null) {
            return perms;
        }
        for (GrantedAuthority a : auth.getAuthorities()) {
            for (Perm p : Perm.values()) {
                if (p.authority().equals(a.getAuthority())) {
                    perms.add(p);
                }
            }
        }
        return perms;
    }
}
