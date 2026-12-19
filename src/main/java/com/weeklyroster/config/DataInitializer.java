package com.weeklyroster.config;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.security.crypto.password.PasswordEncoder;

import com.weeklyroster.entity.Employee;
import com.weeklyroster.entity.Role;
import com.weeklyroster.entity.Shift;
import com.weeklyroster.entity.ShiftType;
import com.weeklyroster.entity.User;
import com.weeklyroster.repository.EmployeeRepository;
import com.weeklyroster.repository.ShiftRepository;
import com.weeklyroster.repository.UserRepository;

@Configuration
@EnableConfigurationProperties(ShiftCapacityProperties.class)
public class DataInitializer {
	private static final Logger log = LoggerFactory.getLogger(DataInitializer.class);

	@Bean
	CommandLineRunner seedData(UserRepository userRepository, EmployeeRepository employeeRepository,
			ShiftRepository shiftRepository, PasswordEncoder passwordEncoder,
			ShiftCapacityProperties capacityProperties, CsvEmployeeLoader csvEmployeeLoader,
			org.springframework.jdbc.core.JdbcTemplate jdbcTemplate,
			Environment environment,
			@Value("${wrms.sync.auto-seed-on-empty:true}") boolean autoSeedOnEmpty,
			@Value("${wrms.sync.auto-sync-on-startup:false}") boolean autoSyncOnStartup,
			@org.springframework.beans.factory.annotation.Autowired(required = false) com.weeklyroster.service.EmployeeMasterSyncService employeeMasterSyncService) {
		return args -> {
			fixSqliteAuditActionCheckConstraint(jdbcTemplate);
			migrateWorkingDaysColumns(jdbcTemplate);
			migrateRosterAssignmentColumns(jdbcTemplate);
			migrateHistoricalImportColumns(jdbcTemplate);
			migrateEmployeeDatesColumns(jdbcTemplate);
			migrateDateShiftPreferenceColumns(jdbcTemplate);
			System.out.println(">>> SEED DATA EXECUTING <<<");
			capacityProperties.asMap().forEach((type, defaultCapacity) -> {
				var existingOpt = shiftRepository.findByShiftType(type);
				if (existingOpt.isPresent()) {
					Shift existing = existingOpt.get();
					boolean needsSave = false;
					if (existing.getStartTime() == null || existing.getEndTime() == null) {
						setShiftTimingDefaults(existing, type);
						needsSave = true;
					}
					if (needsSave) {
						shiftRepository.save(existing);
					}
				} else {
					Shift created = new Shift();
					created.setShiftType(type);
					created.setCapacity(defaultCapacity);
					created.setActive(true);
					setShiftTimingDefaults(created, type);
					shiftRepository.save(created);
				}
			});
			shiftRepository.findByShiftType(ShiftType.OFF).orElseGet(() -> {
				Shift shift = new Shift();
				shift.setShiftType(ShiftType.OFF);
				shift.setCapacity(0);
				shift.setActive(true);
				shift.setOvernight(false);
				return shiftRepository.save(shift);
			});

			boolean isProdProfile = environment != null
					&& environment.acceptsProfiles(Profiles.of("prod", "production"));
			boolean isTestProfile = environment != null
					&& environment.acceptsProfiles(Profiles.of("test"));

			List<User> existingAdmins = userRepository.findByRole(Role.ROLE_ADMIN);
			if (existingAdmins.isEmpty()) {
				String envAdminUsername = System.getenv("ADMIN_USERNAME");
				String envAdminPassword = System.getenv("ADMIN_PASSWORD");
				if (isProdProfile) {
					if (envAdminUsername == null || envAdminUsername.isBlank()
							|| envAdminPassword == null || envAdminPassword.isBlank()
							|| "Admin@123".equals(envAdminPassword.trim())) {
						log.warn("[SECURITY] Skipping bootstrap admin seeding in prod profile: explicit non-default ADMIN_USERNAME and ADMIN_PASSWORD environment variables are required.");
					} else {
						User admin = new User();
						admin.setUsername(envAdminUsername.trim().toLowerCase());
						admin.setPassword(passwordEncoder.encode(envAdminPassword));
						admin.setRole(Role.ROLE_ADMIN);
						admin.setEnabled(true);
						userRepository.save(admin);
					}
				} else {
					String adminUsername = (envAdminUsername != null && !envAdminUsername.isBlank())
							? envAdminUsername.trim().toLowerCase()
							: "admin";
					String adminPassword = (envAdminPassword != null && !envAdminPassword.isBlank())
							? envAdminPassword
							: "Admin@123";
					User admin = new User();
					admin.setUsername(adminUsername);
					admin.setPassword(passwordEncoder.encode(adminPassword));
					admin.setRole(Role.ROLE_ADMIN);
					admin.setEnabled(true);
					userRepository.save(admin);
				}
			}

			// Clean up any stray ephemeral test employees and orphaned test user accounts left in local database
			employeeRepository.findAll().stream()
					.filter(e -> (e.getEmployeeCode() != null && e.getEmployeeCode().toUpperCase().startsWith("B73LOCAL"))
							|| "SQLite".equalsIgnoreCase(e.getFirstName())
							|| "Tester".equalsIgnoreCase(e.getLastName())
							|| ("AutoFirst".equalsIgnoreCase(e.getFirstName()) && "AutoLast".equalsIgnoreCase(e.getLastName())
									&& e.getEmail() != null && e.getEmail().toLowerCase().endsWith("@example.com"))
							|| ("LifecycleUpdated".equalsIgnoreCase(e.getFirstName()) && "UserUpdated".equalsIgnoreCase(e.getLastName())
									&& e.getEmail() != null && e.getEmail().toLowerCase().endsWith("@example.com")))
					.forEach(e -> {
						User linked = e.getUser();
						String code = e.getEmployeeCode();
						e.setUser(null);
						employeeRepository.saveAndFlush(e);
						employeeRepository.delete(e);
						employeeRepository.flush();
						if (linked != null && linked.getId() != null) {
							userRepository.findById(linked.getId()).ifPresent(userRepository::delete);
						}
						if (code != null) {
							userRepository.findByUsernameIgnoreCase(code).ifPresent(userRepository::delete);
						}
					});

			// Clean orphaned test-only user rows with no linked employee
			java.util.Set<Long> linkedUserIds = employeeRepository.findAll().stream()
					.map(Employee::getUser)
					.filter(java.util.Objects::nonNull)
					.map(User::getId)
					.filter(java.util.Objects::nonNull)
					.collect(java.util.stream.Collectors.toSet());
			userRepository.findAll().stream()
					.filter(u -> u.getRole() == Role.ROLE_EMPLOYEE
							&& u.getId() != null
							&& !linkedUserIds.contains(u.getId())
							&& u.getUsername() != null
							&& (u.getUsername().toLowerCase().startsWith("b73local")
									|| "sqlitetest".equalsIgnoreCase(u.getUsername())))
					.forEach(userRepository::delete);

			long currentEmpCount = employeeRepository.count();

			if (!isProdProfile) {
				if (currentEmpCount == 0 && autoSeedOnEmpty) {
					if (employeeMasterSyncService != null && employeeMasterSyncService.resolveCanonicalFile().exists()) {
						employeeMasterSyncService.syncOnStartup();
					} else {
						List<SeedEmployee> employees = csvEmployeeLoader.loadEmployees();
						for (SeedEmployee seed : employees) {
							if ("AutoFirst".equalsIgnoreCase(seed.getFirstName())
									|| "LifecycleUpdated".equalsIgnoreCase(seed.getFirstName())
									|| (seed.getEmail() != null && seed.getEmail().toLowerCase().endsWith("@example.com"))) {
								continue;
							}
							if (!employeeRepository.existsByEmployeeCode(seed.getEmployeeCode())) {
								Employee emp = new Employee();
								emp.setEmployeeCode(seed.getEmployeeCode());
								emp.setFirstName(seed.getFirstName());
								emp.setLastName(seed.getLastName() == null ? "" : seed.getLastName());
								emp.setEmail(seed.getEmail());
								emp.setGender(seed.getGender());
								if (seed.getContactNumber() != null) {
									emp.setContactNumber(seed.getContactNumber());
								}
								employeeRepository.save(emp);
							}
						}
					}
				} else if (autoSyncOnStartup && employeeMasterSyncService != null) {
					employeeMasterSyncService.syncOnStartup();
				}
			}

			List<User> allUsers = userRepository.findAll();
			for (Employee emp : employeeRepository.findAll()) {
				String uname = emp.getEmployeeCode().toLowerCase();
				boolean isNewUser = false;
				User user = allUsers.stream()
						.filter(u -> u.getUsername() != null && u.getUsername().equalsIgnoreCase(uname))
						.findFirst()
						.orElse(null);
				if (user == null) {
					if (isProdProfile) {
						String envDefaultEmpPass = System.getenv("DEFAULT_EMPLOYEE_PASSWORD");
						if (envDefaultEmpPass == null || envDefaultEmpPass.isBlank()
								|| "password123".equals(envDefaultEmpPass.trim())) {
							log.warn("[SECURITY] Skipping default employee credential seeding in prod profile for '{}': set non-default DEFAULT_EMPLOYEE_PASSWORD or create user accounts explicitly.", uname);
							continue;
						}
						isNewUser = true;
						user = new User();
						user.setUsername(uname);
						user.setRole(Role.ROLE_EMPLOYEE);
						user.setPassword(passwordEncoder.encode(envDefaultEmpPass));
						user.setEnabled(emp.isActive());
						user = userRepository.save(user);
					} else {
						isNewUser = true;
						user = new User();
						user.setUsername(uname);
						user.setRole(Role.ROLE_EMPLOYEE);
						user.setPassword(passwordEncoder.encode("password123"));
						user.setEnabled(emp.isActive());
						user = userRepository.save(user);
					}
				} else if (user.isEnabled() != emp.isActive() || user.getRole() == null) {
					user.setEnabled(emp.isActive());
					if (user.getRole() == null) {
						user.setRole(Role.ROLE_EMPLOYEE);
					}
					user = userRepository.save(user);
				}
				boolean empNeedsSave = false;
				if (emp.getUser() == null || !emp.getUser().getId().equals(user.getId())) {
					emp.setUser(user);
					empNeedsSave = true;
				}
				if (emp.getLastName() == null) {
					emp.setLastName("");
					empNeedsSave = true;
				}
				if (empNeedsSave) {
					employeeRepository.save(emp);
				}
				if (isNewUser) {
					System.out.println("  -> Initialized credentials for new employee user: " + uname);
				}
			}

			// BATCH 116: Seed employee scheduling configurations (Department, Dev Team, Night Caps, Pairing)
			seedEmployeeSchedulingAttributes(employeeRepository);
		};
	}

	private void seedEmployeeSchedulingAttributes(EmployeeRepository employeeRepository) {
		List<Employee> allEmployees = employeeRepository.findAll();
		Employee rajat = null;
		Employee prachi = null;
		for (Employee emp : allEmployees) {
			boolean changed = false;
			String code = emp.getEmployeeCode() != null ? emp.getEmployeeCode().toUpperCase() : "";
			String first = emp.getFirstName() != null ? emp.getFirstName().toLowerCase() : "";

			if (code.equals("EMP004") || code.equals("EMP006") || first.contains("sapna") || first.contains("divyansh")) {
				if (!"DEVELOPMENT".equalsIgnoreCase(emp.getDepartment()) || !emp.isDevelopmentTeam()) {
					emp.setDepartment("DEVELOPMENT");
					emp.setDevelopmentTeam(true);
					changed = true;
				}
			} else {
				if (emp.getDepartment() == null) {
					emp.setDepartment("OPERATIONS");
					emp.setDevelopmentTeam(false);
					changed = true;
				}
			}

			if (code.equals("EMP001") || first.contains("rajat")) {
				rajat = emp;
				if (emp.getMaxNightsPerWeek() == null || emp.getMaxNightsPerWeek() != 1) {
					emp.setMaxNightsPerWeek(1);
					changed = true;
				}
			} else if (code.equals("EMP002") || first.contains("prachi")) {
				prachi = emp;
			} else if (code.equals("EMP007") || first.contains("sambhav")) {
				if (emp.getMaxNightsPerWeek() == null || emp.getMaxNightsPerWeek() != 1) {
					emp.setMaxNightsPerWeek(1);
					changed = true;
				}
			} else if (code.equals("EMP003") || first.contains("shriram") || first.contains("sriram")) {
				if (emp.getMaxNightsPerWeek() == null || emp.getMaxNightsPerWeek() != 2) {
					emp.setMaxNightsPerWeek(2);
					changed = true;
				}
			} else if (code.equals("EMP005") || first.contains("tushar")) {
				if (emp.getMaxNightsPerWeek() == null || emp.getMaxNightsPerWeek() != 2) {
					emp.setMaxNightsPerWeek(2);
					changed = true;
				}
			} else if (first.contains("jeevan")) {
				if (emp.getMaxNightsPerWeek() == null) {
					emp.setMaxNightsPerWeek(3);
					changed = true;
				}
			}

			if (changed) {
				employeeRepository.save(emp);
			}
		}

		if (rajat != null && prachi != null) {
			boolean changedPair = false;
			if (rajat.getPairedEmployeeId() == null || !rajat.getPairedEmployeeId().equals(prachi.getId())) {
				rajat.setPairedEmployeeId(prachi.getId());
				employeeRepository.save(rajat);
				changedPair = true;
			}
			if (prachi.getPairedEmployeeId() == null || !prachi.getPairedEmployeeId().equals(rajat.getId())) {
				prachi.setPairedEmployeeId(rajat.getId());
				employeeRepository.save(prachi);
				changedPair = true;
			}
			if (changedPair) {
				System.out.println("  -> Synchronized pairing attributes for EMP001 & EMP002");
			}
		}
	}

	private void setShiftTimingDefaults(Shift shift, ShiftType type) {
		if (type == ShiftType.MORNING) {
			shift.setStartTime(java.time.LocalTime.of(7, 0));
			shift.setEndTime(java.time.LocalTime.of(15, 0));
			shift.setOvernight(false);
		} else if (type == ShiftType.GENERAL) {
			shift.setStartTime(java.time.LocalTime.of(9, 30));
			shift.setEndTime(java.time.LocalTime.of(18, 0));
			shift.setOvernight(false);
		} else if (type == ShiftType.EVENING) {
			shift.setStartTime(java.time.LocalTime.of(14, 0));
			shift.setEndTime(java.time.LocalTime.of(22, 0));
			shift.setOvernight(false);
		} else if (type == ShiftType.NIGHT) {
			shift.setStartTime(java.time.LocalTime.of(22, 0));
			shift.setEndTime(java.time.LocalTime.of(7, 0));
			shift.setOvernight(true);
		}
	}

	private void fixSqliteAuditActionCheckConstraint(org.springframework.jdbc.core.JdbcTemplate jdbcTemplate) {
		try {
			String driverName = jdbcTemplate.execute((java.sql.Connection conn) -> conn.getMetaData().getDriverName());
			if (driverName == null || !driverName.toLowerCase().contains("sqlite")) {
				return;
			}
			List<String> ddlList = jdbcTemplate.query(
					"SELECT sql FROM sqlite_master WHERE type='table' AND name='system_audit_logs'",
					(rs, rowNum) -> rs.getString("sql"));
			if (ddlList.isEmpty()) {
				return;
			}
			String ddl = ddlList.get(0);
			if (ddl == null) {
				return;
			}
			if (ddl.contains("audit_action") && ddl.toLowerCase().contains("check")
					&& (!ddl.contains("ADMIN_RECOVERY_REQUESTED")
							|| !ddl.contains("HISTORICAL_IMPORT_CONFIRMED")
							|| !ddl.contains("HISTORICAL_IMPORT_ROLLED_BACK"))) {
				System.out.println(">>> Migrating SQLite system_audit_logs to remove restrictive CHECK constraint <<<");
				List<String> indexSqls = jdbcTemplate.query(
						"SELECT sql FROM sqlite_master WHERE type='index' AND tbl_name='system_audit_logs' AND sql IS NOT NULL",
						(rs, rowNum) -> rs.getString("sql"));

				jdbcTemplate.execute("PRAGMA foreign_keys = OFF;");
				jdbcTemplate.execute("DROP TABLE IF EXISTS system_audit_logs_backup;");
				jdbcTemplate.execute("CREATE TABLE system_audit_logs_backup AS SELECT * FROM system_audit_logs;");
				jdbcTemplate.execute("DROP TABLE system_audit_logs;");

				String cleanDdl = ddl.replaceAll("(?is)\\s*check\\s*\\(\\s*audit_action\\s+in\\s*\\([^)]*\\)\\s*\\)", "");
				jdbcTemplate.execute(cleanDdl);
				jdbcTemplate.execute("INSERT INTO system_audit_logs SELECT * FROM system_audit_logs_backup;");
				jdbcTemplate.execute("DROP TABLE system_audit_logs_backup;");

				for (String idxSql : indexSqls) {
					try {
						jdbcTemplate.execute(idxSql);
					} catch (Exception ignored) {
					}
				}
				jdbcTemplate.execute("PRAGMA foreign_keys = ON;");
				System.out.println(">>> SQLite system_audit_logs constraint migration completed successfully! <<<");
			}
		} catch (Exception e) {
			System.err.println("Notice: SQLite check constraint migration skipped or encountered: " + e.getMessage());
		}
	}

		private void migrateRosterAssignmentColumns(org.springframework.jdbc.core.JdbcTemplate jdbcTemplate) {
		try {
			jdbcTemplate.execute("ALTER TABLE roster_assignments ADD COLUMN manual_assignment BOOLEAN DEFAULT 0");
			System.out.println(">>> Added manual_assignment column to roster_assignments <<<");
		} catch (Exception ignored) {
		}
		try {
			jdbcTemplate.execute("ALTER TABLE roster_assignments ADD COLUMN assignment_source VARCHAR(30) DEFAULT 'AUTOMATIC'");
			System.out.println(">>> Added assignment_source column to roster_assignments <<<");
		} catch (Exception ignored) {
		}
		try {
			jdbcTemplate.execute("ALTER TABLE roster_assignments ADD COLUMN shift_start_time TIME NULL");
		} catch (Exception ignored) {}
		try {
			jdbcTemplate.execute("ALTER TABLE roster_assignments ADD COLUMN shift_end_time TIME NULL");
		} catch (Exception ignored) {}
		try {
			jdbcTemplate.execute("ALTER TABLE roster_assignments ADD COLUMN shift_overnight BOOLEAN NULL");
		} catch (Exception ignored) {}
		try {
			jdbcTemplate.execute("ALTER TABLE roster_assignments ADD COLUMN import_batch_id BIGINT NULL");
			System.out.println(">>> Added import_batch_id column to roster_assignments <<<");
		} catch (Exception ignored) {}
		try {
			int updatedManual = jdbcTemplate.update("UPDATE roster_assignments SET manual_assignment = 0 WHERE manual_assignment IS NULL");
			if (updatedManual > 0) {
				System.out.println(">>> Repaired " + updatedManual + " NULL manual_assignment rows in roster_assignments <<<");
			}
		} catch (Exception ignored) {
		}
		try {
			int updatedSource = jdbcTemplate.update("UPDATE roster_assignments SET assignment_source = 'AUTOMATIC' WHERE assignment_source IS NULL");
			if (updatedSource > 0) {
				System.out.println(">>> Repaired " + updatedSource + " NULL assignment_source rows in roster_assignments <<<");
			}
		} catch (Exception ignored) {
		}
	}

	private void migrateWorkingDaysColumns(org.springframework.jdbc.core.JdbcTemplate jdbcTemplate) {
		try {
			jdbcTemplate.execute("ALTER TABLE roster_cycles ADD COLUMN working_days INT DEFAULT 6");
			System.out.println(">>> Added working_days column to roster_cycles <<<");
		} catch (Exception ignored) {
			// Column already exists or table not yet created
		}
		try {
			jdbcTemplate.execute("ALTER TABLE roster_cycles ADD COLUMN import_batch_id BIGINT NULL");
			System.out.println(">>> Added import_batch_id column to roster_cycles <<<");
		} catch (Exception ignored) {
			// Column already exists or table not yet created
		}
		try {
			jdbcTemplate.execute("ALTER TABLE roster_generation_history ADD COLUMN working_days INT DEFAULT 6");
			System.out.println(">>> Added working_days column to roster_generation_history <<<");
		} catch (Exception ignored) {
			// Column already exists or table not yet created
		}
	}

	private void migrateEmployeeDatesColumns(org.springframework.jdbc.core.JdbcTemplate jdbcTemplate) {
		try {
			jdbcTemplate.execute("ALTER TABLE employees ADD COLUMN joining_date DATE NULL");
			System.out.println(">>> Added joining_date column to employees <<<");
		} catch (Exception ignored) {}
		try {
			jdbcTemplate.execute("ALTER TABLE employees ADD COLUMN resignation_date DATE NULL");
			System.out.println(">>> Added resignation_date column to employees <<<");
		} catch (Exception ignored) {}
		try {
			jdbcTemplate.execute("ALTER TABLE employees ADD COLUMN department VARCHAR(80) DEFAULT 'OPERATIONS'");
			System.out.println(">>> Added department column to employees <<<");
		} catch (Exception ignored) {}
		try {
			jdbcTemplate.execute("ALTER TABLE employees ADD COLUMN development_team BOOLEAN DEFAULT 0");
			System.out.println(">>> Added development_team column to employees <<<");
		} catch (Exception ignored) {}
		try {
			jdbcTemplate.execute("ALTER TABLE employees ADD COLUMN max_nights_per_week INT NULL");
			System.out.println(">>> Added max_nights_per_week column to employees <<<");
		} catch (Exception ignored) {}
		try {
			jdbcTemplate.execute("ALTER TABLE employees ADD COLUMN paired_employee_id BIGINT NULL");
			System.out.println(">>> Added paired_employee_id column to employees <<<");
		} catch (Exception ignored) {}
	}

	private void migrateDateShiftPreferenceColumns(org.springframework.jdbc.core.JdbcTemplate jdbcTemplate) {
		try {
			jdbcTemplate.execute("ALTER TABLE date_shift_preferences ADD COLUMN preference_type VARCHAR(30) DEFAULT 'PREFERRED'");
			System.out.println(">>> Added preference_type column to date_shift_preferences <<<");
		} catch (Exception ignored) {}
	}

	private void migrateHistoricalImportColumns(org.springframework.jdbc.core.JdbcTemplate jdbcTemplate) {
		String[] alters = {
				"ALTER TABLE historical_import_batches ADD COLUMN rolled_back_by VARCHAR(100) NULL",
				"ALTER TABLE historical_import_batches ADD COLUMN rolled_back_at DATETIME(6) NULL",
				"ALTER TABLE historical_import_batches ADD COLUMN rollback_reason VARCHAR(500) NULL",
				"ALTER TABLE historical_import_batches ADD COLUMN imported_records_snapshot_json LONGTEXT NULL",
				"ALTER TABLE historical_import_batches ADD COLUMN version BIGINT DEFAULT 0"
		};
		for (String ddl : alters) {
			try {
				jdbcTemplate.execute(ddl);
			} catch (Exception ignored) {}
		}
		try {
			jdbcTemplate.update("UPDATE historical_import_batches SET version = 0 WHERE version IS NULL");
		} catch (Exception ignored) {}
	}
}