package com.weeklyroster.service;

import com.weeklyroster.dto.request.EmployeeRequest;
import com.weeklyroster.dto.response.AdminFullEmployeeProfileResponse;
import com.weeklyroster.dto.response.DateShiftPreferenceResponse;
import com.weeklyroster.dto.response.EmployeeResponse;
import com.weeklyroster.dto.response.LeaveResponse;
import com.weeklyroster.dto.response.RecurringShiftPreferenceResponse;
import com.weeklyroster.entity.Employee;
import com.weeklyroster.entity.RecurringPreferenceType;
import com.weeklyroster.entity.Role;
import com.weeklyroster.entity.ShiftType;
import com.weeklyroster.entity.User;
import com.weeklyroster.exception.BusinessException;
import com.weeklyroster.exception.ResourceNotFoundException;
import com.weeklyroster.repository.DateShiftPreferenceRepository;
import com.weeklyroster.repository.EmployeePreferenceRepository;
import com.weeklyroster.repository.EmployeeRepository;
import com.weeklyroster.repository.LeaveRequestRepository;
import com.weeklyroster.repository.RecurringShiftPreferenceRepository;
import com.weeklyroster.repository.RosterAssignmentRepository;
import com.weeklyroster.repository.UserRepository;
import java.time.LocalDate;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EmployeeService {
	private final EmployeeRepository employeeRepository;
	private final UserRepository userRepository;
	private final PasswordEncoder passwordEncoder;
	private final DevCredentialMirrorService devCredentialMirrorService;
	private final EmployeePreferenceRepository preferenceRepository;

	@Autowired(required = false)
	private RecurringShiftPreferenceRepository recurringShiftPreferenceRepository;

	@Autowired(required = false)
	private DateShiftPreferenceRepository dateShiftPreferenceRepository;

	@Autowired(required = false)
	private LeaveRequestRepository leaveRequestRepository;

	@Autowired(required = false)
	private RosterAssignmentRepository assignmentRepository;

	@Autowired(required = false)
	private EmployeeMasterSyncService employeeMasterSyncService;

	public void setEmployeeMasterSyncService(EmployeeMasterSyncService employeeMasterSyncService) {
		this.employeeMasterSyncService = employeeMasterSyncService;
	}

	public EmployeeService(EmployeeRepository employeeRepository, UserRepository userRepository,
			PasswordEncoder passwordEncoder) {
		this(employeeRepository, userRepository, passwordEncoder, null, null);
	}

	@Autowired
	public EmployeeService(EmployeeRepository employeeRepository, UserRepository userRepository,
			PasswordEncoder passwordEncoder,
			@Autowired(required = false) DevCredentialMirrorService devCredentialMirrorService,
			@Autowired(required = false) EmployeePreferenceRepository preferenceRepository) {
		this.employeeRepository = employeeRepository;
		this.userRepository = userRepository;
		this.passwordEncoder = passwordEncoder;
		this.devCredentialMirrorService = devCredentialMirrorService;
		this.preferenceRepository = preferenceRepository;
	}

	private Map<Long, String> loadShiftPreferenceMap() {
		if (preferenceRepository == null) return Collections.emptyMap();
		List<com.weeklyroster.entity.EmployeePreference> all = preferenceRepository.findAllByOrderByCreatedAtDesc();
		Map<Long, String> map = new HashMap<>();
		for (com.weeklyroster.entity.EmployeePreference p : all) {
			if (p.getEmployee() != null && p.getStatus() == com.weeklyroster.entity.PreferenceStatus.APPROVED) {
				if (!map.containsKey(p.getEmployee().getId())) {
					String s = p.getPreferredShiftTypes();
					if (s != null && !s.isBlank()) {
						map.put(p.getEmployee().getId(), s);
					}
				}
			}
		}
		return map;
	}

	private String loadShiftPreference(Long employeeId) {
		if (preferenceRepository == null || employeeId == null) return null;
		return preferenceRepository.findTopByEmployeeIdAndStatusOrderByCreatedAtDesc(employeeId, com.weeklyroster.entity.PreferenceStatus.APPROVED)
				.map(com.weeklyroster.entity.EmployeePreference::getPreferredShiftTypes)
				.filter(s -> s != null && !s.isBlank())
				.orElse(null);
	}

	@Transactional(readOnly = true)
	public List<EmployeeResponse> all() {
		Map<Long, String> prefMap = loadShiftPreferenceMap();
		return employeeRepository.findAllByOrderByIdAsc().stream()
				.map(e -> toResponse(e, prefMap.get(e.getId())))
				.toList();
	}

	@Transactional(readOnly = true)
	public List<EmployeeResponse> active() {
		Authentication auth = SecurityContextHolder.getContext().getAuthentication();
		boolean isAdmin = !authenticationIsAuthenticated(auth) || isCurrentUserAdmin();
		String currentUsername = getCurrentUsername();
		Map<Long, String> prefMap = isAdmin ? loadShiftPreferenceMap() : Collections.emptyMap();
		return employeeRepository.findByActiveTrueOrderByIdAsc().stream()
				.map(e -> {
					boolean isSelf = currentUsername != null && (
							(e.getUser() != null && currentUsername.equalsIgnoreCase(e.getUser().getUsername()))
									|| (e.getEmployeeCode() != null && currentUsername.equalsIgnoreCase(e.getEmployeeCode())));
					if (isAdmin || isSelf) {
						return toResponse(e, isAdmin ? prefMap.get(e.getId()) : loadShiftPreference(e.getId()));
					}
					return toDirectorySafeResponse(e);
				})
				.toList();
	}

	@Transactional(readOnly = true)
	public synchronized String generateNextEmployeeCode() {
		List<String> codes = employeeRepository.findAllEmployeeCodes();
		int maxNum = 0;
		int digitCount = 3;
		String prefix = "EMP";

		java.util.regex.Pattern empPattern = java.util.regex.Pattern.compile("^EMP(\\d+)$", java.util.regex.Pattern.CASE_INSENSITIVE);
		boolean foundEmp = false;

		for (String code : codes) {
			if (code == null) continue;
			java.util.regex.Matcher m = empPattern.matcher(code.trim());
			if (m.matches()) {
				String numStr = m.group(1);
				try {
					int num = Integer.parseInt(numStr);
					if (num > maxNum) {
						maxNum = num;
						digitCount = Math.max(digitCount, numStr.length());
					}
					foundEmp = true;
				} catch (NumberFormatException ignored) {}
			}
		}

		if (!foundEmp) {
			java.util.regex.Pattern generalPattern = java.util.regex.Pattern.compile("^([A-Za-z]+)(\\d+)$");
			for (String code : codes) {
				if (code == null) continue;
				java.util.regex.Matcher m = generalPattern.matcher(code.trim().toUpperCase());
				if (m.matches()) {
					String p = m.group(1);
					String numStr = m.group(2);
					try {
						int num = Integer.parseInt(numStr);
						if (num > maxNum) {
							maxNum = num;
							prefix = p;
							digitCount = Math.max(digitCount, numStr.length());
						}
					} catch (NumberFormatException ignored) {}
				}
			}
		}

		int nextNum = maxNum + 1;
		int targetDigits = Math.max(digitCount, String.valueOf(nextNum).length());
		String nextCode = String.format("%s%0" + targetDigits + "d", prefix, nextNum);

		while (employeeRepository.existsByEmployeeCode(nextCode)) {
			nextNum++;
			targetDigits = Math.max(digitCount, String.valueOf(nextNum).length());
			nextCode = String.format("%s%0" + targetDigits + "d", prefix, nextNum);
		}
		return nextCode;
	}

	@Transactional
	public synchronized EmployeeResponse create(EmployeeRequest request) {
		String code = request.employeeCode();
		if (code == null || code.isBlank()) {
			code = generateNextEmployeeCode();
		} else {
			code = code.trim().toUpperCase();
		}

		if (employeeRepository.existsByEmployeeCode(code)) {
			if (code.matches("^EMP\\d+$")) {
				code = generateNextEmployeeCode();
			}
			if (employeeRepository.existsByEmployeeCode(code)) {
				throw new BusinessException("Employee code already exists: " + code);
			}
		}
		if (employeeRepository.existsByEmail(request.email())) {
			throw new BusinessException("Employee email already exists");
		}

		String targetUsername = (request.username() != null && !request.username().isBlank())
				? request.username().trim().toLowerCase()
				: code.toLowerCase();
		if (userRepository.existsByUsernameIgnoreCase(targetUsername)) {
			throw new BusinessException("Username already exists: " + targetUsername);
		}
		String rawPassword = (request.password() != null && !request.password().isBlank())
				? request.password()
				: "password123";
		User user = new User();
		user.setUsername(targetUsername);
		user.setPassword(passwordEncoder.encode(rawPassword));
		user.setRole(Role.ROLE_EMPLOYEE);
		user.setEnabled(true);
		user = userRepository.save(user);

		Employee employee = new Employee();
		apply(employee, request);
		employee.setEmployeeCode(code);
		employee.setUser(user);

		Employee saved;
		try {
			saved = employeeRepository.save(employee);
		} catch (org.springframework.dao.DataIntegrityViolationException dive) {
			if (dive.getMessage() != null && dive.getMessage().toLowerCase().contains("employee_code")) {
				throw new BusinessException("Duplicate Employee ID detected. Please retry with a freshly generated ID.");
			}
			throw dive;
		}

		if (devCredentialMirrorService != null) {
			devCredentialMirrorService.updateProfile(saved, request.password() == null ? "password123" : request.password());
		}
		if (employeeMasterSyncService != null) {
			employeeMasterSyncService.exportCanonicalCsv();
		}
		return toResponse(saved);
	}

	@Transactional
	public EmployeeResponse update(Long id, EmployeeRequest request) {
		Employee employee = employeeRepository.findById(id)
				.orElseThrow(() -> new ResourceNotFoundException("Employee not found"));
		String normalizedCode = request.employeeCode() != null ? request.employeeCode().trim().toUpperCase() : "";
		if (normalizedCode.isBlank()) {
			throw new BusinessException("Employee code is required");
		}
		if (!employee.getEmployeeCode().equalsIgnoreCase(normalizedCode)
				&& employeeRepository.existsByEmployeeCode(normalizedCode)) {
			throw new BusinessException("Employee code already exists");
		}
		if (!employee.getEmail().equalsIgnoreCase(request.email().trim()) && employeeRepository.existsByEmail(request.email().trim())) {
			throw new BusinessException("Employee email already exists");
		}
		if (request.pairedEmployeeId() != null) {
			if (request.pairedEmployeeId().equals(id)) {
				throw new BusinessException("An employee cannot be paired with themselves");
			}
			if (!employeeRepository.existsById(request.pairedEmployeeId())) {
				throw new ResourceNotFoundException("Paired employee not found with id: " + request.pairedEmployeeId());
			}
		}
		apply(employee, request);
		employee.setEmployeeCode(normalizedCode);
		String expectedUsername = normalizedCode.toLowerCase();
		User empUser = employee.getUser();
		if (empUser == null) {
			empUser = userRepository.findByUsernameIgnoreCase(expectedUsername).orElseGet(() -> {
				User u = new User();
				u.setUsername(expectedUsername);
				u.setRole(Role.ROLE_EMPLOYEE);
				u.setPassword(passwordEncoder.encode(
						(request.password() != null && !request.password().isBlank()) ? request.password() : "password123"));
				u.setEnabled(employee.isActive());
				return userRepository.save(u);
			});
			employee.setUser(empUser);
		} else {
			boolean userChanged = false;
			if (!expectedUsername.equalsIgnoreCase(empUser.getUsername())) {
				if (userRepository.existsByUsernameIgnoreCase(expectedUsername)) {
					throw new BusinessException("Cannot sync login ID '" + expectedUsername + "' because username already exists");
				}
				empUser.setUsername(expectedUsername);
				userChanged = true;
			}
			if (empUser.isEnabled() != employee.isActive()) {
				empUser.setEnabled(employee.isActive());
				userChanged = true;
			}
			if (request.password() != null && !request.password().isBlank()) {
				empUser.setPassword(passwordEncoder.encode(request.password()));
				userChanged = true;
			}
			if (userChanged) {
				userRepository.save(empUser);
			}
		}
		Employee saved = employeeRepository.save(employee);
		if (devCredentialMirrorService != null) {
			devCredentialMirrorService.updateProfile(saved, request.password());
		}
		if (employeeMasterSyncService != null) {
			employeeMasterSyncService.exportCanonicalCsv();
		}
		return toResponse(saved);
	}

	@Transactional(readOnly = true)
	public EmployeeResponse getMyProfile() {
		Authentication auth = SecurityContextHolder.getContext().getAuthentication();
		if (auth == null || !authenticationIsAuthenticated(auth)) {
			throw new org.springframework.security.access.AccessDeniedException("Authentication required to access profile");
		}
		String username = auth.getName();
		Employee employee = employeeRepository.findByUserUsernameIgnoreCase(username)
				.or(() -> employeeRepository.findByEmployeeCodeIgnoreCase(username))
				.orElseThrow(() -> new ResourceNotFoundException("Employee profile not found for user: " + username));
		return toResponse(employee);
	}

	@Transactional
	public EmployeeResponse updateMyProfile(com.weeklyroster.dto.request.UpdateMyProfileRequest request) {
		Authentication auth = SecurityContextHolder.getContext().getAuthentication();
		if (auth == null || !authenticationIsAuthenticated(auth)) {
			throw new org.springframework.security.access.AccessDeniedException("Authentication required to update profile");
		}
		String username = auth.getName();
		Employee employee = employeeRepository.findByUserUsernameIgnoreCase(username)
				.or(() -> employeeRepository.findByEmployeeCodeIgnoreCase(username))
				.orElseThrow(() -> new ResourceNotFoundException("Employee profile not found for user: " + username));

		if (request.email() != null && !request.email().trim().equalsIgnoreCase(employee.getEmail())) {
			String newEmail = request.email().trim().toLowerCase();
			if (employeeRepository.existsByEmail(newEmail)) {
				throw new BusinessException("Email address already in use by another employee");
			}
			employee.setEmail(newEmail);
		}

		if (request.firstName() != null && !request.firstName().trim().isEmpty()) {
			employee.setFirstName(request.firstName().trim());
		}
		if (request.lastName() != null) {
			employee.setLastName(request.lastName().trim());
		}
		if (request.contactNumber() != null) {
			employee.setContactNumber(request.contactNumber().trim());
		}

		Employee saved = employeeRepository.save(employee);
		if (devCredentialMirrorService != null) {
			devCredentialMirrorService.updateProfile(saved, null);
		}
		if (employeeMasterSyncService != null) {
			employeeMasterSyncService.exportCanonicalCsv();
		}
		return toResponse(saved);
	}

	@Transactional(readOnly = true)
	public EmployeeResponse getById(Long id) {
		Employee emp = employeeRepository.findById(id)
				.orElseThrow(() -> new ResourceNotFoundException("Employee not found"));
		Authentication auth = SecurityContextHolder.getContext().getAuthentication();
		if (authenticationIsAuthenticated(auth) && !isCurrentUserAdmin()) {
			String currentUsername = getCurrentUsername();
			boolean isSelf = currentUsername != null && (
					(emp.getUser() != null && currentUsername.equalsIgnoreCase(emp.getUser().getUsername()))
							|| (emp.getEmployeeCode() != null && currentUsername.equalsIgnoreCase(emp.getEmployeeCode())));
			if (!isSelf) {
				throw new org.springframework.security.access.AccessDeniedException("You are not authorized to view another employee's profile");
			}
		}
		return toResponse(emp);
	}

	private boolean authenticationIsAuthenticated(Authentication auth) {
		return auth != null && auth.isAuthenticated() && !"anonymousUser".equals(auth.getName());
	}

	private String getCurrentUsername() {
		try {
			Authentication auth = SecurityContextHolder.getContext().getAuthentication();
			if (authenticationIsAuthenticated(auth)) {
				return auth.getName();
			}
		} catch (Exception ignored) {}
		return null;
	}

	private boolean isCurrentUserAdmin() {
		try {
			Authentication auth = SecurityContextHolder.getContext().getAuthentication();
			if (auth != null && auth.getAuthorities() != null) {
				return auth.getAuthorities().stream().anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
			}
		} catch (Exception ignored) {}
		return false;
	}

	private EmployeeResponse toDirectorySafeResponse(Employee employee) {
		return new EmployeeResponse(
				employee.getId(),
				employee.getEmployeeCode(),
				employee.getFirstName(),
				employee.getLastName(),
				"",
				employee.getGender(),
				employee.isActive(),
				null,
				null,
				null,
				employee.getJoiningDate(),
				null,
				employee.getDepartment() != null ? employee.getDepartment() : "OPERATIONS",
				employee.isDevelopmentTeam(),
				employee.getMaxNightsPerWeek(),
				employee.getPairedEmployeeId()
		);
	}

	@Transactional
	public void delete(Long id) {
		Employee emp = employeeRepository.findById(id)
				.orElseThrow(() -> new ResourceNotFoundException("Employee not found"));
		emp.setActive(false);
		if (emp.getUser() != null) {
			emp.getUser().setEnabled(false);
		}
		if (employeeMasterSyncService != null) {
			employeeMasterSyncService.exportCanonicalCsv();
		}
	}

	@Transactional
	public void toggleStatus(Long id) {
		Employee emp = employeeRepository.findById(id)
				.orElseThrow(() -> new ResourceNotFoundException("Employee not found"));

		emp.setActive(!emp.isActive());

		if (emp.getUser() != null) {
			emp.getUser().setEnabled(emp.isActive());
			userRepository.save(emp.getUser());
		} else if (emp.isActive() && emp.getEmployeeCode() != null && !emp.getEmployeeCode().isBlank()) {
			String expectedUsername = emp.getEmployeeCode().trim().toLowerCase();
			User user = userRepository.findByUsernameIgnoreCase(expectedUsername).orElseGet(() -> {
				User u = new User();
				u.setUsername(expectedUsername);
				u.setRole(Role.ROLE_EMPLOYEE);
				u.setPassword(passwordEncoder.encode("password123"));
				u.setEnabled(true);
				return userRepository.save(u);
			});
			user.setEnabled(true);
			emp.setUser(userRepository.save(user));
		}
		if (employeeMasterSyncService != null) {
			employeeMasterSyncService.exportCanonicalCsv();
		}
	}

	private void apply(Employee employee, EmployeeRequest request) {
		employee.setEmployeeCode(request.employeeCode());
		employee.setFirstName(request.firstName());
		employee.setLastName(request.lastName() == null ? "" : request.lastName().trim());
		employee.setEmail(request.email());
		employee.setGender(request.gender());
		if (request.contactNumber() != null) {
			employee.setContactNumber(request.contactNumber().trim());
		}
		if (request.joiningDate() != null) {
			employee.setJoiningDate(request.joiningDate());
		}
		if (request.resignationDate() != null) {
			employee.setResignationDate(request.resignationDate());
		}
		if (request.department() != null) {
			employee.setDepartment(request.department());
		}
		if (request.developmentTeam() != null) {
			employee.setDevelopmentTeam(request.developmentTeam());
		}
		if (request.maxNightsPerWeek() != null) {
			employee.setMaxNightsPerWeek(request.maxNightsPerWeek());
		}
		if (request.pairedEmployeeId() != null) {
			employee.setPairedEmployeeId(request.pairedEmployeeId());
		}
	}

	public EmployeeResponse toResponse(Employee employee) {
		return toResponse(employee, loadShiftPreference(employee.getId()));
	}

	public EmployeeResponse toResponse(Employee employee, String shiftPreference) {
		boolean isAdmin = false;
		try {
			Authentication auth = SecurityContextHolder.getContext().getAuthentication();
			if (auth != null && auth.getAuthorities() != null) {
				isAdmin = auth.getAuthorities().stream().anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
			}
		} catch (Exception ignored) {}

		LocalDate resDate = isAdmin ? employee.getResignationDate() : null;
		return new EmployeeResponse(employee.getId(), employee.getEmployeeCode(), employee.getFirstName(),
				employee.getLastName(), employee.getEmail(), employee.getGender(), employee.isActive(),
				employee.getUser() == null ? null : employee.getUser().getUsername(),
				employee.getContactNumber(), shiftPreference, employee.getJoiningDate(), resDate,
				employee.getDepartment() != null ? employee.getDepartment() : "OPERATIONS",
				employee.isDevelopmentTeam(), employee.getMaxNightsPerWeek(), employee.getPairedEmployeeId());
	}

	@Transactional(readOnly = true)
	public AdminFullEmployeeProfileResponse getFullProfile(Long id) {
		Employee emp = employeeRepository.findById(id)
				.orElseThrow(() -> new ResourceNotFoundException("Employee not found"));

		String shiftPref = loadShiftPreference(emp.getId());
		List<RecurringShiftPreferenceResponse> recList = Collections.emptyList();
		if (recurringShiftPreferenceRepository != null) {
			recList = recurringShiftPreferenceRepository.findByEmployeeId(emp.getId()).stream()
					.map(rp -> new RecurringShiftPreferenceResponse(
							rp.getId(), rp.getEmployee().getId(),
							rp.getEmployee().getEmployeeCode(),
							rp.getEmployee().getFirstName() + " " + (rp.getEmployee().getLastName() != null ? rp.getEmployee().getLastName() : ""),
							rp.getDayOfWeek(), rp.getShiftType(),
							rp.getPreferenceType(),
							rp.getStartDate(), rp.getEndDate(),
							rp.isActive(), rp.getReason(), rp.getCreatedBy(), rp.getCreatedAt(), rp.getUpdatedAt()
					)).toList();
		}

		List<DateShiftPreferenceResponse> dateList = Collections.emptyList();
		if (dateShiftPreferenceRepository != null) {
			dateList = dateShiftPreferenceRepository.findByEmployeeIdOrderByPreferenceDateDesc(emp.getId()).stream()
					.map(dp -> new DateShiftPreferenceResponse(
							dp.getId(), dp.getEmployee().getId(),
							dp.getEmployee().getEmployeeCode(),
							dp.getEmployee().getFirstName() + " " + (dp.getEmployee().getLastName() != null ? dp.getEmployee().getLastName() : ""),
							dp.getPreferenceDate(), dp.getShiftType(),
							dp.getPreferenceType() != null ? dp.getPreferenceType() : RecurringPreferenceType.PREFERRED,
							dp.getReason(), dp.getCreatedBy(), dp.getCreatedAt(), dp.getUpdatedAt(),
							"VALID", null
					)).toList();
		}

		List<LeaveResponse> leaveList = Collections.emptyList();
		if (leaveRequestRepository != null) {
			leaveList = leaveRequestRepository.findByEmployeeIdOrderByRequestedAtDesc(emp.getId()).stream()
					.limit(10)
					.map(lr -> new LeaveResponse(
							lr.getId(), lr.getEmployee().getId(),
							lr.getEmployee().getEmployeeCode(),
							lr.getEmployee().getFirstName() + " " + lr.getEmployee().getLastName(),
							lr.getStartDate(), lr.getEndDate(), lr.getReason(), lr.getStatus(),
							lr.getAdminRemarks(), lr.getRequestedAt(), lr.getReviewedAt(),
							lr.getOriginalStartDate(), lr.getOriginalEndDate(),
							lr.getPendingStartDate(), lr.getPendingEndDate(),
							lr.getModificationReason(), lr.getCancellationReason(), lr.getModifiedAt(),
							lr.getRequestType() != null ? lr.getRequestType() : "LEAVE"
					)).toList();
		}

		long totalAssignments = 0;
		long totalNight = 0;
		long totalOffs = 0;
		if (assignmentRepository != null) {
			totalAssignments = assignmentRepository.countByEmployeeId(emp.getId());
			totalNight = assignmentRepository.countShiftForEmployee(emp.getId(), ShiftType.NIGHT);
			totalOffs = assignmentRepository.countWeeklyOffsForEmployee(emp.getId());
		}

		String role = emp.getUser() != null && emp.getUser().getRole() != null ? emp.getUser().getRole().name() : "ROLE_EMPLOYEE";

		return new AdminFullEmployeeProfileResponse(
				emp.getId(), emp.getEmployeeCode(), emp.getFirstName(), emp.getLastName(),
				emp.getEmail(), emp.getContactNumber(), emp.getGender(),
				emp.getUser() != null ? emp.getUser().getUsername() : null, role,
				emp.getJoiningDate(), emp.getResignationDate(), emp.isActive(),
				shiftPref, recList, dateList, leaveList,
				totalAssignments, totalNight, totalOffs,
				emp.getDepartment() != null ? emp.getDepartment() : "OPERATIONS",
				emp.isDevelopmentTeam(), emp.getMaxNightsPerWeek(), emp.getPairedEmployeeId()
		);
	}
}
