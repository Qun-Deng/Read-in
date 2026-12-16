package com.readingagent.modules.readingagent;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class OverlapProbeTest {
    @Test void verifiesWholeOverlapNotJustLastWords() {
        var prior="before:abcdefghijklmnopqrstuvwxyz!";
        assertThat(OverlapProbe.sameEndpoint(prior,33,"abcdefghijklmnopqrstuvwxyz!after",26)).isTrue();
        assertThat(OverlapProbe.sameEndpoint(prior,33,"XXcdefghijklmnopqrstuvwxyz!after",26)).isFalse();
        assertThat(OverlapProbe.sameEndpoint(prior,33,"abcdefghijklmnopqrstuvwxyz?after",26)).isFalse();
        assertThat(OverlapProbe.sameEndpoint(prior,32,"abcdefghijklmnopqrstuvwxyz!after",26)).isFalse();
    }

    @Test void duplicateProbeMustExtendOrFailClosed() {
        var probe="0123456789ab";
        assertThat(OverlapProbe.suffix(probe+"-"+probe+"!",13)).isEqualTo(probe+"!");
        assertThatThrownBy(()->OverlapProbe.suffix(probe+probe,12)).isInstanceOf(IllegalArgumentException.class);
    }
}
