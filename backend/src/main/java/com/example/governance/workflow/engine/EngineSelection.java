package com.example.governance.workflow.engine;

/**
 * 一次引擎选择的结果说明。reasonText 面向用户，用于解释为什么没有选择 Camel。
 */
public record EngineSelection(String engineId, boolean supported, String reasonCode, String reasonText) {
}
