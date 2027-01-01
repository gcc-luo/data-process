package com.example.governance.dataobject;
import java.util.Locale;
public enum ClassificationLevel {
    PUBLIC, INTERNAL, CONFIDENTIAL;
    public static ClassificationLevel from(String value) {
        if(value==null)return null;
        try { return ClassificationLevel.valueOf(value.trim().toUpperCase(Locale.ROOT)); } catch(IllegalArgumentException e) { return null; }
    }
}
