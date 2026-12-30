package com.folio.dto;

import java.util.List;
import java.util.stream.Collectors;

/** Only speech is exposed to the transcript reader, never frame URLs or analysis metadata. */
public record TimedTranscript(List<TranscriptSegment> segments, boolean incomplete) {
    public static final TimedTranscript EMPTY = new TimedTranscript(List.of(), false);

    public TimedTranscript {
        segments = List.copyOf(segments);
    }

    public String text() {
        return segments.stream().map(TranscriptSegment::text).collect(Collectors.joining("\n"));
    }
}
