package com.weeklyroster.entity;

import java.time.LocalDate;
import java.time.LocalDateTime;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

@Entity
@Table(name = "roster_assignments",
		uniqueConstraints = @UniqueConstraint(columnNames = { "employee_id", "roster_date" }),
		indexes = {
				@Index(name = "idx_assignment_roster_date", columnList = "roster_date"),
				@Index(name = "idx_assignment_cycle_id", columnList = "cycle_id"),
				@Index(name = "idx_assignment_date_shift", columnList = "roster_date, shift_id")
		})
public class RosterAssignment {
	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	private RosterCycle cycle;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	private Employee employee;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	private Shift shift;

	@Column(nullable = false)
	private LocalDate rosterDate;

	@Column(nullable = false)
	private boolean weeklyOff;

	@Column(nullable = false)
	private boolean onLeave;

	@Column(nullable = false)
	private boolean overridden;

	@Column(name = "assignment_reason", length = 255)
	private String assignmentReason;

	@Enumerated(EnumType.STRING)
	@Column(name = "previous_shift_type", length = 30)
	private ShiftType previousShiftType;

	@Column(name = "override_reason", length = 500)
	private String overrideReason;

	@Column(name = "override_created_at")
	private LocalDateTime overrideCreatedAt;

	@Column(name = "manual_assignment")
	private Boolean manualAssignment = Boolean.FALSE;

	@Column(name = "assignment_source", length = 30)
	private String assignmentSource = "AUTOMATIC";

	public Long getId() {
		return id;
	}

	public void setId(Long id) {
		this.id = id;
	}

	public RosterCycle getCycle() {
		return cycle;
	}

	public void setCycle(RosterCycle cycle) {
		this.cycle = cycle;
	}

	public Employee getEmployee() {
		return employee;
	}

	public void setEmployee(Employee employee) {
		this.employee = employee;
	}

	public Shift getShift() {
		return shift;
	}

	public void setShift(Shift shift) {
		this.shift = shift;
	}

	public LocalDate getRosterDate() {
		return rosterDate;
	}

	public void setRosterDate(LocalDate rosterDate) {
		this.rosterDate = rosterDate;
	}

	public boolean isWeeklyOff() {
		return weeklyOff;
	}

	public void setWeeklyOff(boolean weeklyOff) {
		this.weeklyOff = weeklyOff;
	}

	public boolean isOnLeave() {
		return onLeave;
	}

	public void setOnLeave(boolean onLeave) {
		this.onLeave = onLeave;
	}

	public boolean isOverridden() {
		return overridden;
	}

	public void setOverridden(boolean overridden) {
		this.overridden = overridden;
	}

	public String getAssignmentReason() {
		return assignmentReason;
	}

	public void setAssignmentReason(String assignmentReason) {
		this.assignmentReason = assignmentReason;
	}

	public ShiftType getPreviousShiftType() {
		return previousShiftType;
	}

	public void setPreviousShiftType(ShiftType previousShiftType) {
		this.previousShiftType = previousShiftType;
	}

	public String getOverrideReason() {
		return overrideReason;
	}

	public void setOverrideReason(String overrideReason) {
		this.overrideReason = overrideReason;
	}

	public LocalDateTime getOverrideCreatedAt() {
		return overrideCreatedAt;
	}

	public void setOverrideCreatedAt(LocalDateTime overrideCreatedAt) {
		this.overrideCreatedAt = overrideCreatedAt;
	}

	public boolean isManualAssignment() {
		return Boolean.TRUE.equals(this.manualAssignment);
	}

	public Boolean getManualAssignment() {
		return Boolean.TRUE.equals(this.manualAssignment);
	}

	public void setManualAssignment(Boolean manualAssignment) {
		this.manualAssignment = Boolean.TRUE.equals(manualAssignment);
	}

	public void setManualAssignment(boolean manualAssignment) {
		this.manualAssignment = manualAssignment;
	}

	public String getAssignmentSource() {
		return assignmentSource != null ? assignmentSource : "AUTOMATIC";
	}

	public void setAssignmentSource(String assignmentSource) {
		this.assignmentSource = assignmentSource != null ? assignmentSource : "AUTOMATIC";
	}

	@PostLoad
	protected void onPostLoad() {
		if (this.manualAssignment == null) {
			this.manualAssignment = Boolean.FALSE;
		}
		if (this.assignmentSource == null) {
			this.assignmentSource = "AUTOMATIC";
		}
	}

	@PrePersist
	@PreUpdate
	protected void onPrePersistOrUpdate() {
		if (this.manualAssignment == null) {
			this.manualAssignment = Boolean.FALSE;
		}
		if (this.assignmentSource == null) {
			this.assignmentSource = "AUTOMATIC";
		}
	}
}
