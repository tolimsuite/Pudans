package cn.tolim.pudans.contract.creation.dto;

import java.util.List;

public record GenerationTaskFailurePage(List<GenerationTaskFailureSummary> items, String nextCursor) {}
