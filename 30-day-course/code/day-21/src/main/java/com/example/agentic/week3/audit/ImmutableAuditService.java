package com.example.agentic.week3.audit;

import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

/**
 * Append-only SHA-256 hash-chained immutable audit log.
 * Any modification or deletion of a historical record breaks verifyChainIntegrity().
 */
@Service
public class ImmutableAuditService {

    private static final String GENESIS_HASH = "0".repeat(64);
    private final List<AuditEntry> entries = new ArrayList<>();

    public synchronized AuditEntry append(
            String tenantId,
            String actor,
            String action,
            String resourceId,
            String details) {
        String prevHash = entries.isEmpty() ? GENESIS_HASH : entries.get(entries.size() - 1).entryHash();
        String auditId = "AUD-" + UUID.randomUUID().toString().substring(0, 8);
        String occurredAt = Instant.now().toString();
        String entryHash = computeHash(prevHash, auditId, tenantId, actor, action, resourceId, details, occurredAt);
        AuditEntry entry = new AuditEntry(auditId, tenantId, actor, action, resourceId, details, occurredAt, prevHash, entryHash);
        entries.add(entry);
        return entry;
    }

    public synchronized List<AuditEntry> listAll() {
        return List.copyOf(entries);
    }

    public synchronized boolean verifyChainIntegrity() {
        String expectedPrev = GENESIS_HASH;
        for (AuditEntry entry : entries) {
            if (!expectedPrev.equals(entry.prevHash())) {
                return false;
            }
            String recomputed = computeHash(
                    entry.prevHash(), entry.auditId(), entry.tenantId(), entry.actor(),
                    entry.action(), entry.resourceId(), entry.details(), entry.occurredAt());
            if (!recomputed.equals(entry.entryHash())) {
                return false;
            }
            expectedPrev = entry.entryHash();
        }
        return true;
    }

    static String computeHash(
            String prevHash,
            String auditId,
            String tenantId,
            String actor,
            String action,
            String resourceId,
            String details,
            String occurredAt) {
        String payload = String.join("|", prevHash, auditId, tenantId, actor, action, resourceId, details, occurredAt);
        return sha256(payload);
    }

    public static String sha256(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    public record AuditEntry(
            String auditId,
            String tenantId,
            String actor,
            String action,
            String resourceId,
            String details,
            String occurredAt,
            String prevHash,
            String entryHash
    ) {}
}
