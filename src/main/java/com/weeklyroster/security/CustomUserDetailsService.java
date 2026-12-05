package com.weeklyroster.security;

import com.weeklyroster.entity.Employee;
import com.weeklyroster.entity.Role;
import com.weeklyroster.entity.User;
import com.weeklyroster.repository.EmployeeRepository;
import com.weeklyroster.repository.UserRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.IncorrectResultSizeDataAccessException;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

@Service
@Transactional(readOnly = true)
public class CustomUserDetailsService implements UserDetailsService {
    private final UserRepository userRepository;
    private final EmployeeRepository employeeRepository;

    public CustomUserDetailsService(UserRepository userRepository) {
        this(userRepository, null);
    }

    @Autowired
    public CustomUserDetailsService(UserRepository userRepository,
                                    @Autowired(required = false) EmployeeRepository employeeRepository) {
        this.userRepository = userRepository;
        this.employeeRepository = employeeRepository;
    }

    @Override
    public UserDetails loadUserByUsername(String username) throws UsernameNotFoundException {
        if (username == null || username.isBlank()) {
            throw new UsernameNotFoundException("Username cannot be empty");
        }
        String clean = username.trim();

        // 1. Direct username lookup (e.g. admin, emp001)
        Optional<User> userOpt = userRepository.findByUsernameIgnoreCase(clean);

        // 2. Fallback: Lookup by employeeCode (e.g. EMP001) if not found directly
        if (userOpt.isEmpty() && employeeRepository != null) {
            userOpt = employeeRepository.findByEmployeeCodeIgnoreCase(clean)
                    .map(this::resolveUser)
                    .filter(u -> u != null);
        }

        // 3. Fallback: Lookup by email address if still not found
        if (userOpt.isEmpty() && employeeRepository != null) {
            try {
                userOpt = employeeRepository.findByEmailIgnoreCase(clean)
                        .map(this::resolveUser)
                        .filter(u -> u != null);
            } catch (IncorrectResultSizeDataAccessException ignored) {
                userOpt = Optional.empty();
            }
        }

        User user = userOpt.orElseThrow(() -> new UsernameNotFoundException("User not found: " + username));
        boolean employeeActive = resolveEmployeeActiveStatus(user);
        return new UserPrincipal(user, employeeActive);
    }

    private User resolveUser(Employee emp) {
        if (emp == null) {
            return null;
        }
        User u = emp.getUser();
        if (u != null) {
            if (u.getId() != null) {
                return userRepository.findById(u.getId()).orElse(u);
            }
            return u;
        }
        if (emp.getEmployeeCode() != null && !emp.getEmployeeCode().isBlank()) {
            return userRepository.findByUsernameIgnoreCase(emp.getEmployeeCode().trim()).orElse(null);
        }
        return null;
    }

    private boolean resolveEmployeeActiveStatus(User user) {
        if (user == null || user.getRole() != Role.ROLE_EMPLOYEE || employeeRepository == null) {
            return true;
        }
        if (user.getId() != null) {
            Optional<Employee> byUserId = employeeRepository.findByUserId(user.getId());
            if (byUserId.isPresent()) {
                return byUserId.get().isActive();
            }
        }
        if (user.getUsername() != null && !user.getUsername().isBlank()) {
            Optional<Employee> byUsername = employeeRepository.findByUserUsernameIgnoreCase(user.getUsername());
            if (byUsername.isPresent()) {
                return byUsername.get().isActive();
            }
        }
        return true;
    }
}
