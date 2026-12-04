package com.example.Ai_Expense_Tracker.security;

import com.example.Ai_Expense_Tracker.ai.CategorySuggestionService;
import com.example.Ai_Expense_Tracker.ai.GeminiClient;
import com.example.Ai_Expense_Tracker.dto.PasswordChangeRequest;
import com.example.Ai_Expense_Tracker.exception.GlobalExceptionHandler;
import com.example.Ai_Expense_Tracker.entity.Category;
import com.example.Ai_Expense_Tracker.entity.Expense;
import com.example.Ai_Expense_Tracker.entity.Role;
import com.example.Ai_Expense_Tracker.entity.User;
import com.example.Ai_Expense_Tracker.repository.CategoryRepository;
import com.example.Ai_Expense_Tracker.repository.ExpenseRepository;
import com.example.Ai_Expense_Tracker.repository.OtpTokenRepository;
import com.example.Ai_Expense_Tracker.repository.UserRepository;
import com.example.Ai_Expense_Tracker.service.ExpenseService;
import com.example.Ai_Expense_Tracker.service.UserService;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.security.Keys;
import io.jsonwebtoken.security.SignatureException;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class BackendSecurityAndAuditTest {

    private static final String TEST_SECRET = "test-only-signing-key-with-at-least-32-bytes-1234";

    @Mock private UserRepository userRepository;
    @Mock private ExpenseRepository expenseRepository;
    @Mock private CategoryRepository categoryRepository;
    @Mock private OtpTokenRepository otpTokenRepository;
    @Mock private CategorySuggestionService categorySuggestionService;
    @Mock private GeminiClient geminiClient;

    @AfterEach
    void cleanupContext() {
        SecurityContextHolder.clearContext();
    }

    private User makeUser(Long id, String username, boolean locked) {
        User u = new User();
        u.setId(id);
        u.setUsername(username);
        u.setEmail(username.toLowerCase() + "@example.com");
        u.setFullName(username + " Test");
        u.setPassword("$2a$10$encodedHashedPasswordValue");
        u.setRoles(Set.of(Role.ROLE_USER));
        u.setLocked(locked);
        return u;
    }

    private void authenticateAs(String username, String role) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        username,
                        null,
                        List.of(new SimpleGrantedAuthority(role))
                )
        );
    }

    @Test
    void jwtServiceGeneratesValidTokenAndRejectsExpiredOrTamperedTokens() {
        JwtService jwtService = new JwtService(TEST_SECRET, 3600000L, new MockEnvironment());
        String token = jwtService.generateToken("alice");

        assertEquals("alice", jwtService.extractUsername(token));

        String tampered = token.substring(0, token.length() - 2) + "xx";
        assertThrows(SignatureException.class, () -> jwtService.extractUsername(tampered));

        String expired = Jwts.builder()
                .setSubject("alice")
                .setIssuedAt(new Date(System.currentTimeMillis() - 10_000))
                .setExpiration(new Date(System.currentTimeMillis() - 1_000))
                .signWith(Keys.hmacShaKeyFor(TEST_SECRET.getBytes(StandardCharsets.UTF_8)), SignatureAlgorithm.HS256)
                .compact();
        assertThrows(ExpiredJwtException.class, () -> jwtService.extractUsername(expired));
    }

    @Test
    void jwtServiceRequiresStrongSecretInProdProfile() {
        MockEnvironment prodEnv = new MockEnvironment();
        prodEnv.setActiveProfiles("prod");

        assertThrows(IllegalStateException.class, () -> new JwtService("", 3600000L, prodEnv));
        assertThrows(IllegalStateException.class, () -> new JwtService("too-short", 3600000L, prodEnv));

        JwtService devService = new JwtService("", 3600000L, new MockEnvironment());
        String token = devService.generateToken("devuser");
        assertEquals("devuser", devService.extractUsername(token));
    }

    @Test
    void jwtFilterRejectsLockedUserAndInvalidTokens() throws Exception {
        JwtService jwtService = new JwtService(TEST_SECRET, 3600000L, new MockEnvironment());
        CustomUserDetailsService detailsService = new CustomUserDetailsService(userRepository);
        JwtFilter filter = new JwtFilter(jwtService, detailsService);

        User lockedUser = makeUser(5L, "lockeduser", true);
        when(userRepository.findByUsername("lockeduser")).thenReturn(Optional.of(lockedUser));

        String validJwt = jwtService.generateToken("lockeduser");
        MockHttpServletRequest lockedReq = new MockHttpServletRequest("GET", "/api/expenses/user/5");
        lockedReq.addHeader("Authorization", "Bearer " + validJwt);
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(lockedReq, new MockHttpServletResponse(), chain);
        assertNull(SecurityContextHolder.getContext().getAuthentication());
        verify(chain).doFilter(any(), any());

        MockHttpServletRequest badReq = new MockHttpServletRequest("GET", "/api/expenses/user/5");
        badReq.addHeader("Authorization", "Bearer invalid.jwt.token");
        FilterChain chain2 = mock(FilterChain.class);
        filter.doFilter(badReq, new MockHttpServletResponse(), chain2);
        assertNull(SecurityContextHolder.getContext().getAuthentication());
        verify(chain2).doFilter(any(), any());

        User activeUser = makeUser(6L, "activeuser", false);
        when(userRepository.findByUsername("activeuser")).thenReturn(Optional.of(activeUser));
        MockHttpServletRequest okReq = new MockHttpServletRequest("GET", "/api/expenses/user/6");
        okReq.addHeader("Authorization", "Bearer " + jwtService.generateToken("activeuser"));
        filter.doFilter(okReq, new MockHttpServletResponse(), mock(FilterChain.class));
        assertNotNull(SecurityContextHolder.getContext().getAuthentication());
        assertEquals("activeuser", SecurityContextHolder.getContext().getAuthentication().getName());
    }

    @Test
    void categoryAndUserSerializationNeverExposesPasswordOrOwnerEntity() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        User owner = makeUser(1L, "alice", false);
        Category category = new Category("Groceries");
        category.setId(10L);
        category.setUser(owner);

        String userJson = mapper.writeValueAsString(owner);
        assertFalse(userJson.contains("encodedHashedPasswordValue"), userJson);
        assertFalse(userJson.contains("\"password\""), userJson);

        String categoryJson = mapper.writeValueAsString(category);
        assertFalse(categoryJson.contains("encodedHashedPasswordValue"), categoryJson);
        assertFalse(categoryJson.contains("\"user\""), categoryJson);
        assertTrue(categoryJson.contains("Groceries"), categoryJson);
    }

    @Test
    void expenseServiceEnforcesOwnershipValidationAndCategoryIsolation() {
        ExpenseService expenseService = new ExpenseService(
                expenseRepository, userRepository, categoryRepository, categorySuggestionService);

        User alice = makeUser(1L, "alice", false);
        User bob = makeUser(2L, "bob", false);
        authenticateAs("alice", "ROLE_USER");
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(alice));

        Expense validExpense = new Expense();
        validExpense.setId(999L);
        validExpense.setDescription("Coffee");
        validExpense.setAmount(120.0);
        validExpense.setDate(LocalDate.of(2026, 12, 4));

        // User A cannot add expense for User B
        assertThrows(AccessDeniedException.class,
                () -> expenseService.addExpense(2L, validExpense, null));

        // User A cannot view User B's expenses
        assertThrows(AccessDeniedException.class,
                () -> expenseService.getUserExpenses(2L));

        // User A cannot attach User B's custom category when adding an expense
        Category bobsCategory = new Category("BobPrivate");
        bobsCategory.setId(55L);
        bobsCategory.setUser(bob);
        when(categoryRepository.findById(55L)).thenReturn(Optional.of(bobsCategory));

        assertThrows(AccessDeniedException.class,
                () -> expenseService.addExpense(1L, validExpense, 55L));

        // Reject invalid amounts & blank descriptions
        Expense negative = new Expense();
        negative.setDescription("Refund");
        negative.setAmount(-50.0);
        assertThrows(IllegalArgumentException.class,
                () -> expenseService.addExpense(1L, negative, null));

        Expense blankDesc = new Expense();
        blankDesc.setDescription("   ");
        blankDesc.setAmount(50.0);
        assertThrows(IllegalArgumentException.class,
                () -> expenseService.addExpense(1L, blankDesc, null));

        // User A cannot update or delete User B's expense
        Expense bobsExpense = new Expense();
        bobsExpense.setId(77L);
        bobsExpense.setDescription("Dinner");
        bobsExpense.setAmount(300.0);
        bobsExpense.setUser(bob);
        when(expenseRepository.findById(77L)).thenReturn(Optional.of(bobsExpense));

        assertThrows(AccessDeniedException.class,
                () -> expenseService.updateExpense(77L, validExpense, null));
        assertThrows(AccessDeniedException.class,
                () -> expenseService.deleteExpense(77L));
    }

    @Test
    void categorySuggestionServiceDoesNotLeakOtherUsersCustomCategories() {
        CategorySuggestionService service = new CategorySuggestionService(geminiClient, categoryRepository);
        User alice = makeUser(1L, "alice", false);
        User bob = makeUser(2L, "bob", false);

        Category systemFood = new Category("Food");
        systemFood.setId(1L);
        Category bobsSecret = new Category("BobsSecretStash");
        bobsSecret.setId(2L);
        bobsSecret.setUser(bob);

        when(categoryRepository.findAll()).thenReturn(List.of(systemFood, bobsSecret));
        when(geminiClient.askGemini(anyString())).thenAnswer(inv -> {
            String prompt = inv.getArgument(0, String.class);
            assertFalse(prompt.contains("BobsSecretStash"), "Prompt leaked another user's category!");
            assertTrue(prompt.contains("Food"), prompt);
            return "BobsSecretStash";
        });
        when(categoryRepository.save(any(Category.class))).thenAnswer(inv -> inv.getArgument(0));

        Category result = service.suggestCategory("Snacks", alice);
        assertNotNull(result);
        assertNotEquals(bob.getId(), result.getUser() != null ? result.getUser().getId() : null);
        assertEquals(alice.getId(), result.getUser().getId());
    }

    @Test
    void userServiceEncodesPasswordsAndRejectsWeakPasswordChanges() {
        PasswordEncoder encoder = new BCryptPasswordEncoder();
        JwtService jwtService = new JwtService(TEST_SECRET, 3600000L, new MockEnvironment());
        UserService userService = new UserService(
                userRepository, encoder, jwtService, expenseRepository, categoryRepository, otpTokenRepository);

        User user = new User();
        user.setUsername("newuser");
        user.setEmail("newuser@example.com");
        user.setFullName("New User");
        user.setPassword("PlainPass123");

        when(userRepository.findByUsername("newuser")).thenReturn(Optional.empty());
        when(userRepository.findByEmail("newuser@example.com")).thenReturn(Optional.empty());
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));

        userService.registerUser(user);
        assertNotEquals("PlainPass123", user.getPassword());
        assertTrue(encoder.matches("PlainPass123", user.getPassword()));

        // Enforce ownership and minimum length on password change
        User alice = makeUser(1L, "alice", false);
        alice.setPassword(encoder.encode("OldPass123"));
        authenticateAs("alice", "ROLE_USER");
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(alice));

        assertThrows(AccessDeniedException.class,
                () -> userService.changePassword(2L, new PasswordChangeRequest("OldPass123", "NewPass123")));
        assertThrows(IllegalArgumentException.class,
                () -> userService.changePassword(1L, new PasswordChangeRequest("OldPass123", "123")));
    }

    @Test
    void globalExceptionHandlerSanitizesInternalFrameworkMessages() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();

        var mismatch = new org.springframework.web.method.annotation.MethodArgumentTypeMismatchException(
                "not-a-number", Long.class, "id", null, new NumberFormatException("For input string: \"not-a-number\""));
        var res400 = handler.handleTypeMismatch(mismatch);
        assertEquals(400, res400.getStatusCode().value());
        String msg = String.valueOf(res400.getBody().get("message"));
        assertFalse(msg.contains("java.lang"), msg);
        assertTrue(msg.contains("id"), msg);

        var res500 = handler.handleGenericException(new Exception("SQL detail: relation users failed"));
        assertEquals(500, res500.getStatusCode().value());
        assertFalse(String.valueOf(res500.getBody().get("message")).contains("relation users"));
        assertNull(res500.getBody().get("error"));
    }
}
