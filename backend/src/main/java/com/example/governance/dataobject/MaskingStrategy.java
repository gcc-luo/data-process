package com.example.governance.dataobject;
import java.util.Locale;
public enum MaskingStrategy {
    NONE, MASK, HASH, EMPTY, PARTIAL;
    public static MaskingStrategy from(String value) {
        if(value==null)return null;
        try { return MaskingStrategy.valueOf(value.trim().toUpperCase(Locale.ROOT)); } catch(IllegalArgumentException e) { return null; }
    }
    public static MaskingStrategy defaultFor(ClassificationLevel level) {
        return switch (level) { case PUBLIC -> NONE; case INTERNAL -> PARTIAL; case CONFIDENTIAL -> MASK; };
    }
}
