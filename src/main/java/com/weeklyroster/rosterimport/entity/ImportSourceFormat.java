package com.weeklyroster.rosterimport.entity;

/**
 * File formats supported by the historical roster import extractors.
 */
public enum ImportSourceFormat {
    CSV,
    XLS,
    XLSX,
    PDF,
    JPG,
    JPEG,
    PNG;

    public boolean isImage() {
        return this == JPG || this == JPEG || this == PNG;
    }

    public boolean isPdf() {
        return this == PDF;
    }
}
