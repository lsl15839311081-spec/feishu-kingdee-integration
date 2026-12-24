package cn.team.integration;

import cn.team.integration.business.assets.BudgetPortalService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BudgetPortalApiTest {
    @Test
    @SuppressWarnings("unchecked")
    void loginModeUsesServerSessionViewerAndIgnoresSpoofedParameter() throws Exception {
        var portal = mock(BudgetPortalService.class);
        var login = mock(ObjectProvider.class);
        var api = new BudgetPortalApi(portal, login, true);
        var request = mock(HttpServletRequest.class);
        var session = mock(HttpSession.class);
        when(request.getSession(false)).thenReturn(session);
        when(session.getAttribute(BudgetPortalApi.SESSION_VIEWER)).thenReturn("u-session");
        when(portal.home("u-session")).thenReturn(null);

        assertThat(api.home("u-attacker", request)).isNull();
        verify(portal).home("u-session");
        verify(portal, never()).home("u-attacker");
    }

    @Test
    void loginModeWithoutSessionDoesNotAcceptSuppliedViewer() throws Exception {
        var portal = mock(BudgetPortalService.class);
        @SuppressWarnings("unchecked")
        var login = mock(ObjectProvider.class);
        var api = new BudgetPortalApi(portal, login, true);
        var request = mock(HttpServletRequest.class);
        when(request.getSession(false)).thenReturn(null);
        when(portal.home(null)).thenReturn(null);

        assertThat(api.home("u-attacker", request)).isNull();
        verify(portal).home(null);
        verify(portal, never()).home("u-attacker");
    }
}
