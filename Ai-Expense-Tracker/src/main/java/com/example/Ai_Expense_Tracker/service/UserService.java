package com.example.Ai_Expense_Tracker.service;

import com.example.Ai_Expense_Tracker.dto.PasswordChangeRequest;
import com.example.Ai_Expense_Tracker.dto.UserDTO;
import com.example.Ai_Expense_Tracker.entity.Category;
import com.example.Ai_Expense_Tracker.entity.Expense;
import com.example.Ai_Expense_Tracker.entity.Role;
import com.example.Ai_Expense_Tracker.entity.User;
import com.example.Ai_Expense_Tracker.repository.CategoryRepository;
import com.example.Ai_Expense_Tracker.repository.ExpenseRepository;
import com.example.Ai_Expense_Tracker.repository.OtpTokenRepository;
import com.example.Ai_Expense_Tracker.repository.UserRepository;
import com.example.Ai_Expense_Tracker.security.JwtService;
import com.example.Ai_Expense_Tracker.security.SecurityUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class UserService {
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final ExpenseRepository expenseRepository;
    private final CategoryRepository categoryRepository;
    private final OtpTokenRepository otpTokenRepository;

    @Transactional
    public UserDTO registerUser(User user) {
        if (userRepository.findByUsername(user.getUsername()).isPresent()) {
            throw new RuntimeException("Username already exists!");
        }
        if (userRepository.findByEmail(user.getEmail()).isPresent()) {
            throw new RuntimeException("Email already exists!");
        }

        if (user.getRoles() == null || user.getRoles().isEmpty()) {
            user.setRoles(Set.of(Role.ROLE_USER));
        }
        user.setPassword(passwordEncoder.encode(user.getPassword()));

        User savedUser = userRepository.save(user);
        return convertToDTO(savedUser);
    }

    public UserDTO getUserById(Long id) {
        requireOwnerOrAdmin(id);
        User user = userRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("User not found!"));
        return convertToDTO(user);
    }

    public Map<String, Object> loginUser(String username, String password) {
        Map<String, Object> response = new HashMap<>();
        Optional<User> userOpt = userRepository.findByUsernameOrEmail(username, username);
//        Optional<User> userOpt = userRepository.findByUsername(username);

        if (userOpt.isPresent()) {
            User user = userOpt.get();
            if (user.isLocked()) {
                response.put("success", false);
                response.put("message", "User is locked!");
                return response;
            }
            if (passwordEncoder.matches(password, user.getPassword())) {

                String token = jwtService.generateToken(user.getUsername());

                response.put("success", true);
                response.put("message", "Login successful!");
                response.put("token", token);
                response.put("userId", user.getId());
                response.put("username", user.getUsername());
                response.put("fullName", user.getFullName());
            } else {
                response.put("success", false);
                response.put("message", "Invalid password!");
            }
        } else {
            response.put("success", false);
            response.put("message", "User not found!");
        }

        return response;
    }

    public Map<String, Object> setUserLocked(Long userId, boolean locked) {
        if (!SecurityUtil.hasRole("ROLE_ADMIN")) {
            throw new AccessDeniedException("Access denied");
        }
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new RuntimeException("User not found!"));
        user.setLocked(locked);
        userRepository.save(user);

        Map<String, Object> response = new HashMap<>();
        response.put("success", true);
        response.put("userId", user.getId());
        response.put("locked", user.isLocked());
        return response;
    }

    private UserDTO convertToDTO(User user) {
        UserDTO dto = new UserDTO();
        dto.setId(user.getId());
        dto.setUsername(user.getUsername());
        dto.setEmail(user.getEmail());
        dto.setFullName(user.getFullName());
        if (user.getRoles() != null) {
            dto.setRoles(user.getRoles().stream()
                    .map(Enum::name)
                    .collect(Collectors.toSet()));
        }
        return dto;
    }

    private void requireOwnerOrAdmin(Long userId) {
        if (SecurityUtil.hasRole("ROLE_ADMIN")) {
            return;
        }
        String username = SecurityUtil.currentUsername();
        if (username == null) {
            throw new AccessDeniedException("Not authenticated");
        }
        User current = userRepository.findByUsername(username)
                .orElseThrow(() -> new RuntimeException("User not found!"));
        if (!current.getId().equals(userId)) {
            throw new AccessDeniedException("Access denied");
        }
    }
    @Transactional
    public void changePassword(Long id, PasswordChangeRequest request) {
        // 1. Security Check: Ensure the logged-in user owns this account
        requireOwnerOrAdmin(id);

        if (request == null || request.getCurrentPassword() == null || request.getCurrentPassword().isBlank()) {
            throw new IllegalArgumentException("Current password is required");
        }
        validatePasswordStrength(request.getNewPassword());

        // 2. Locate user in database
        User user = userRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("User not found!"));

        // 3. Verify current password matches database encrypted hash
        if (!passwordEncoder.matches(request.getCurrentPassword(), user.getPassword())) {
            throw new RuntimeException("Incorrect current password!");
        }

        // 4. Securely hash the new password and save cleanly
        user.setPassword(passwordEncoder.encode(request.getNewPassword()));
        userRepository.save(user);
    }

    @Transactional
    public void resetPasswordByEmail(String email, String newPassword) {
        validatePasswordStrength(newPassword);
        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> new RuntimeException("User not found with email: " + email));
        
        user.setPassword(passwordEncoder.encode(newPassword));
        userRepository.save(user);
    }

    private void validatePasswordStrength(String password) {
        if (password == null || password.isBlank() || password.length() < 6 || password.length() > 100) {
            throw new IllegalArgumentException("Password must be 6 to 100 characters");
        }
    }

    @Transactional
    public UserDTO updateUserProfile(Long userId, Map<String, Object> updates) {
        requireOwnerOrAdmin(userId);
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new RuntimeException("User not found!"));

        if (updates != null) {
            if (updates.containsKey("name") && updates.get("name") != null) {
                String newName = String.valueOf(updates.get("name")).trim();
                if (!newName.isEmpty()) {
                    if (newName.length() < 2 || newName.length() > 100) {
                        throw new IllegalArgumentException("Full name must be 2 to 100 characters");
                    }
                    user.setFullName(newName);
                }
            }
            if (updates.containsKey("fullName") && updates.get("fullName") != null) {
                String newFullName = String.valueOf(updates.get("fullName")).trim();
                if (!newFullName.isEmpty()) {
                    if (newFullName.length() < 2 || newFullName.length() > 100) {
                        throw new IllegalArgumentException("Full name must be 2 to 100 characters");
                    }
                    user.setFullName(newFullName);
                }
            }
        }

        User saved = userRepository.save(user);
        log.info("Updated profile for user ID: {}", userId);
        return convertToDTO(saved);
    }

    @Transactional
    public void deleteUserAccount(Long userId) {
        // 1. Strictly enforce that only the account owner or an admin can trigger deletion
        requireOwnerOrAdmin(userId);

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new RuntimeException("User not found with ID: " + userId));

        log.info("Starting safe transactional deletion of account for user ID: {} ({})", userId, user.getUsername());

        // 2. Delete all expenses created by this user
        List<Expense> expenses = expenseRepository.findByUserId(userId);
        if (expenses != null && !expenses.isEmpty()) {
            expenseRepository.deleteAll(expenses);
            log.info("Deleted {} expense records for user ID: {}", expenses.size(), userId);
        }

        // 3. Delete custom categories created by this user and detach any lingering references
        List<Category> customCategories = categoryRepository.findByUserId(userId);
        if (customCategories != null && !customCategories.isEmpty()) {
            for (Category cat : customCategories) {
                List<Expense> orphanExpenses = expenseRepository.findByCategoryId(cat.getId());
                if (orphanExpenses != null && !orphanExpenses.isEmpty()) {
                    for (Expense exp : orphanExpenses) {
                        exp.setCategory(null);
                    }
                    expenseRepository.saveAll(orphanExpenses);
                }
            }
            categoryRepository.deleteAll(customCategories);
            log.info("Deleted {} custom categories for user ID: {}", customCategories.size(), userId);
        }

        // 4. Delete any pending OTP tokens for this user's email
        if (user.getEmail() != null && !user.getEmail().isBlank()) {
            otpTokenRepository.deleteByEmail(user.getEmail().trim());
        }

        // 5. Clear roles to prevent any cascade issues with ElementCollection
        if (user.getRoles() != null) {
            user.getRoles().clear();
        }

        // 6. Delete user account record
        userRepository.delete(user);
        log.info("Successfully completed safe deletion of user account ID: {}", userId);
    }
}
