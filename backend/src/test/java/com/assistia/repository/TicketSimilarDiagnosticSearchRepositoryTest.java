package com.assistia.repository;

import com.assistia.entity.Ticket;
import com.assistia.entity.TicketCategory;
import com.assistia.entity.TicketPriority;
import com.assistia.entity.TicketStatus;
import com.assistia.entity.User;
import com.assistia.entity.UserRole;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.data.domain.PageRequest;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
class TicketSimilarDiagnosticSearchRepositoryTest {
    @Autowired TicketRepository ticketRepository;
    @Autowired UserRepository userRepository;

    @Test
    void excludesCurrentAndUnresolvedTicketsFromHistoricalSearch() {
        User creator = userRepository.saveAndFlush(
                new User("diagnostic-search@assistia.local", "Diagnostic", "Search", UserRole.USER, "IT"));
        Ticket current = save(creator, "VPN connection failure", TicketStatus.OPEN);
        Ticket resolved = save(creator, "VPN connection failed after DNS change", TicketStatus.RESOLVED);
        Ticket closed = save(creator, "VPN connection outage", TicketStatus.CLOSED);
        save(creator, "VPN connection issue still being investigated", TicketStatus.IN_PROGRESS);

        List<Ticket> results = ticketRepository.searchSimilarDiagnosticTickets(
                "VPN connection", TicketCategory.VPN, current.getId(),
                List.of(TicketStatus.RESOLVED, TicketStatus.CLOSED), PageRequest.of(0, 5));

        assertThat(results).extracting(Ticket::getId)
                .containsExactlyInAnyOrder(resolved.getId(), closed.getId());
    }

    private Ticket save(User creator, String title, TicketStatus status) {
        return ticketRepository.saveAndFlush(new Ticket(
                title, "VPN connection test description.", status, TicketPriority.MEDIUM,
                TicketCategory.VPN, creator, null));
    }
}
