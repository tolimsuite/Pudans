package cn.tolim.pudans.contract.creation.dto;

import java.time.Instant;

public record GenerationTaskFailureSummary(
        GenerationTaskSummary task,
        String adminNote,
        String adminNoteUpdatedBy,
        Instant adminNoteUpdatedAt,
        String adminNoteSource) {}
