package space.hackspace.points.domain;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface MemberRepository extends JpaRepository<Member, String> {

    List<Member> findByDisplayName(String displayName);

    /**
     * Members who have made at least one claim themselves (pressed the button, not merely been added), which is
     * what makes them eligible as co-claimers.
     */
    @Query("""
            select m from Member m where exists
              (select 1 from Completion c where c.userSub = m.sub and c.claimerSub = m.sub)
            order by lower(m.displayName)""")
    List<Member> claimers();
}
