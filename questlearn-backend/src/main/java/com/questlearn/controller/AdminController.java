package com.questlearn.controller;

import com.questlearn.dto.AdminStatsDto;
import com.questlearn.dto.AdminTelemetryDto;
import com.questlearn.dto.AppUserPrincipal;
import com.questlearn.dto.AuditEntryDto;
import com.questlearn.dto.DemoPasswordRotation;
import com.questlearn.dto.DemoPasswordStatus;
import com.questlearn.dto.TempPasswordResponse;
import com.questlearn.dto.UpdateRoleRequest;
import com.questlearn.dto.UserDto;
import com.questlearn.service.AdminService;
import com.questlearn.service.TelemetryService;
import com.questlearn.service.VerityAiClient;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/admin")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
@Tag(name = "Administration", description = "User moderation and platform statistics")
public class AdminController {

    private final AdminService adminService;
    private final TelemetryService telemetryService;
    private final VerityAiClient verityClient;

    @GetMapping("/users")
    @Operation(summary = "One page of accounts, optionally filtered by name or email")
    public com.questlearn.dto.AdminUserPage users(
            @RequestParam(required = false) String query,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        return adminService.listUsers(query, page, size);
    }

    @PatchMapping("/users/{userId}/role")
    @Operation(summary = "Change a user's role")
    public UserDto updateRole(@PathVariable Long userId,
                              @Valid @RequestBody UpdateRoleRequest request,
                              @AuthenticationPrincipal AppUserPrincipal principal) {
        return adminService.updateRole(userId, request.role(), principal);
    }

    @DeleteMapping("/users/{userId}")
    @Operation(summary = "Delete an account and the work attached to it")
    public ResponseEntity<Void> deleteUser(@PathVariable Long userId,
                                           @AuthenticationPrincipal AppUserPrincipal principal) {
        adminService.deleteUser(userId, principal);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/users/{userId}/reset-password")
    @Operation(summary = "Issue a one-time temporary password for a locked-out account")
    public TempPasswordResponse resetPassword(@PathVariable Long userId,
                                              @AuthenticationPrincipal AppUserPrincipal principal) {
        return adminService.resetPassword(userId, principal);
    }

    /**
     * Open to instructors as well as admins: "let me retry that quiz" is a support
     * ticket that lands with the teacher, and the service refuses any course they do
     * not own.
     */
    @DeleteMapping("/users/{userId}/modules/{moduleId}/progress")
    @PreAuthorize("hasAnyRole('INSTRUCTOR','ADMIN')")
    @Operation(summary = "Reset one learner's progress on one node so they can retry it")
    public UserDto resetProgress(@PathVariable Long userId,
                                 @PathVariable Long moduleId,
                                 @AuthenticationPrincipal AppUserPrincipal principal) {
        return adminService.resetProgress(userId, moduleId, principal);
    }

    @GetMapping("/audit")
    @Operation(summary = "Recent privileged actions, newest first")
    public List<AuditEntryDto> audit() {
        return adminService.auditTrail();
    }

    @GetMapping("/demo-password")
    @Operation(summary = "Whether the shared demo password is a startup value or was rotated here")
    public DemoPasswordStatus demoPassword() {
        return adminService.demoPasswordStatus();
    }

    @PostMapping("/demo-password/rotate")
    @Operation(summary = "Give every demo account a new shared password, shown once in the response")
    public DemoPasswordRotation rotateDemoPassword(@AuthenticationPrincipal AppUserPrincipal principal) {
        return adminService.rotateDemoPassword(principal);
    }

    @GetMapping("/stats")
    public AdminStatsDto stats() {
        return adminService.stats();
    }

    @GetMapping("/telemetry")
    @Operation(summary = "Uptime, request counts, tail latency and the recent server errors")
    public AdminTelemetryDto telemetry() {
        return telemetryService.snapshot();
    }

    /**
     * Verifies the VerityAI service account from the process that holds its one
     * session, and reports the outcome in the body instead of as an error.
     */
    @PostMapping("/verity/verify")
    @Operation(summary = "Verify the VerityAI service account by signing in again")
    public VerityAiClient.Verification verifyVerity() {
        return verityClient.verify();
    }
}
