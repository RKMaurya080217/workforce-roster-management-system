package com.weeklyroster.rosterimport.extractor;

import com.weeklyroster.rosterimport.dto.ExtractedRawSheet;
import com.weeklyroster.rosterimport.dto.ValidatedRosterFile;
import com.weeklyroster.rosterimport.entity.ImportSourceFormat;
import java.util.List;

/**
 * Contract for deterministic tabular extraction from validated historical roster files.
 */
public interface RosterFileExtractor {

    boolean supports(ImportSourceFormat format);

    List<ExtractedRawSheet> extract(ValidatedRosterFile validatedFile);
}
