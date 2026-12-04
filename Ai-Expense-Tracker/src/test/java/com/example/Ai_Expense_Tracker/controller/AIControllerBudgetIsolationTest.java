package com.example.Ai_Expense_Tracker.controller;

import com.example.Ai_Expense_Tracker.ai.*;
import com.example.Ai_Expense_Tracker.dto.InsightResponseDTO;
import com.example.Ai_Expense_Tracker.entity.Role;
import com.example.Ai_Expense_Tracker.entity.User;
import com.example.Ai_Expense_Tracker.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AIControllerBudgetIsolationTest {

    @Mock private GeminiClient geminiClient;
    @Mock private CategorySuggestionService categorySuggestionService;
    @Mock private SpendingInsightService spendingInsightService;
    @Mock private NaturalLanguageQueryService nlQueryService;
    @Mock private BudgetPredictionService budgetPredictionService;
    @Mock private UserRepository userRepository;

    @InjectMocks
    private AIController aiController;

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    private void authenticateAs(String username, String role) {
        var auth = new UsernamePasswordAuthenticationToken(
                username,
                null,
                List.of(new SimpleGrantedAuthority(role))
        );
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    @Test
    void allowsOwnerToPredictOwnBudget() {
        authenticateAs("Ajay", "ROLE_USER");
        User ajay = new User();
        ajay.setId(2L);
        ajay.setUsername("Ajay");
        ajay.setRoles(Set.of(Role.ROLE_USER));

        when(userRepository.findByUsername("Ajay")).thenReturn(Optional.of(ajay));
        when(budgetPredictionService.predictNextMonthBudget(2L)).thenReturn("Budget Prediction for January 2027:");

        ResponseEntity<String> res = aiController.predictBudget(2L);

        assertEquals(200, res.getStatusCode().value());
        assertEquals("Budget Prediction for January 2027:", res.getBody());
    }

    @Test
    void rejectsUserPredictingAnotherUsersBudget() {
        authenticateAs("OtherUser", "ROLE_USER");
        User other = new User();
        other.setId(99L);
        other.setUsername("OtherUser");
        other.setRoles(Set.of(Role.ROLE_USER));

        when(userRepository.findByUsername("OtherUser")).thenReturn(Optional.of(other));

        assertThrows(AccessDeniedException.class, () -> aiController.predictBudget(2L));
    }

    @Test
    void allowsAdminToPredictAnyUsersBudget() {
        authenticateAs("admin", "ROLE_ADMIN");
        when(budgetPredictionService.predictNextMonthBudget(2L)).thenReturn("Admin view forecast");

        ResponseEntity<String> res = aiController.predictBudget(2L);

        assertEquals(200, res.getStatusCode().value());
        assertEquals("Admin view forecast", res.getBody());
    }

    @Test
    void allowsOwnerToQueryOwnExpensesAndRejectsOtherUser() {
        authenticateAs("Ajay", "ROLE_USER");
        User ajay = new User();
        ajay.setId(2L);
        ajay.setUsername("Ajay");
        ajay.setRoles(Set.of(Role.ROLE_USER));

        when(userRepository.findByUsername("Ajay")).thenReturn(Optional.of(ajay));
        when(nlQueryService.answerQuery(2L, "How much on food?")).thenReturn("Rs 700.00");

        ResponseEntity<String> okRes = aiController.queryExpenses(2L, java.util.Map.of("question", "How much on food?"));
        assertEquals(200, okRes.getStatusCode().value());
        assertEquals("Rs 700.00", okRes.getBody());

        assertThrows(AccessDeniedException.class,
                () -> aiController.queryExpenses(99L, java.util.Map.of("question", "How much on food?")));
    }

    @Test
    void enforcesOwnershipAndAdminAccessOnInsightsEndpoint() {
        authenticateAs("Ajay", "ROLE_USER");
        User ajay = new User();
        ajay.setId(2L);
        ajay.setUsername("Ajay");
        ajay.setRoles(Set.of(Role.ROLE_USER));

        when(userRepository.findByUsername("Ajay")).thenReturn(Optional.of(ajay));
        when(spendingInsightService.getSpendingInsights(2L))
                .thenReturn(new InsightResponseDTO("Great progress!", 500.0, 2L, 16.67));

        ResponseEntity<?> ownRes = aiController.getInsights(2L);
        assertEquals(200, ownRes.getStatusCode().value());

        assertThrows(AccessDeniedException.class, () -> aiController.getInsights(99L));

        authenticateAs("admin", "ROLE_ADMIN");
        when(spendingInsightService.getSpendingInsights(99L))
                .thenReturn(new InsightResponseDTO("Admin check", 100.0, 1L, 3.33));
        ResponseEntity<?> adminRes = aiController.getInsights(99L);
        assertEquals(200, adminRes.getStatusCode().value());
    }

    @Test
    void restrictsGeminiTestEndpointToAdminOnly() {
        authenticateAs("Ajay", "ROLE_USER");
        assertThrows(AccessDeniedException.class, () -> aiController.testGemini("hello"));

        authenticateAs("admin", "ROLE_ADMIN");
        when(geminiClient.askGemini("hello")).thenReturn("ok");
        ResponseEntity<String> adminRes = aiController.testGemini("hello");
        assertEquals(200, adminRes.getStatusCode().value());
        assertEquals("ok", adminRes.getBody());
    }
}
