package org.pih.warehouse.core

import grails.testing.web.controllers.ControllerUnitTest
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.validation.ObjectError
import spock.lang.Specification
import spock.lang.Unroll
import testutil.MessageLocalizerStub
import testutil.ObjectMapperTestInitializer

import org.pih.warehouse.core.exception.BadRequestException
import org.pih.warehouse.core.exception.ForbiddenException
import org.pih.warehouse.core.exception.NotAuthenticatedException
import org.pih.warehouse.core.exception.NotFoundException
import org.pih.warehouse.core.http.JsonSerializer
import org.pih.warehouse.core.mapper.MapperComponentResolver
import org.pih.warehouse.product.Product

@Unroll
class CustomErrorsControllerSpec extends Specification implements ControllerUnitTest<CustomErrorsController> {

    static final String BROWSER_USER_AGENT = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"
    static final String BROWSER_PAGE_LOAD_ACCEPT = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
    static final String AXIOS_ACCEPT = "application/json, text/plain, */*"

    Closure doWithConfig() {{ config ->
        // Mirrors our current configuration in application.yml. We ignore the Accept header of browsers.
        config.grails.mime.disable.accept.header.userAgents = ["Gecko", "WebKit", "Presto", "Trident"]
    }}

    void setup() {
        MapperComponentResolver mapperComponentResolver = new MapperComponentResolver(Optional.empty(), Optional.empty())
        controller.jsonSerializer = new JsonSerializer(new ObjectMapperTestInitializer(mapperComponentResolver).initialize())
        controller.messageLocalizer = MessageLocalizerStub.MESSAGE_LOCALIZER_STUB
    }

    void 'handleNotFound should render the not found page for browser page loads'() {
        given:
        givenBrowserPageLoad()
        request.setAttribute("exception", new NotFoundException("123", Product))

        when:
        controller.handleNotFound()

        then:
        assert response.format == "all"  // Grails ignores the accept header
        assert response.status == HttpStatus.NOT_FOUND.value()
        assert view == "/errors/notFound"
        assert model.errorMessage == "errors.resourceWithIdNotFound.message"
    }

    void 'handleNotFound should render JSON for #scenario'() {
        given:
        request.addHeader(HttpHeaders.USER_AGENT, userAgent)
        if (accept) {
            request.addHeader(HttpHeaders.ACCEPT, accept)
        }
        if (format) {
            params.format = format
        }
        request.setAttribute("exception", new NotFoundException("123", Product))

        when:
        controller.handleNotFound()

        then:
        assert response.status == HttpStatus.NOT_FOUND.value()
        assert response.contentType.startsWith("application/json")
        assert response.json.status == HttpStatus.NOT_FOUND.value()
        assert response.json.errorMessage == "errors.resourceWithIdNotFound.message"

        where:
        scenario                                    | userAgent          | accept                   | format
        "AJAX requests from the browser (axios)"    | BROWSER_USER_AGENT | AXIOS_ACCEPT             | null
        "non-browser clients that accept anything"  | "curl/8.5.0"       | "*/*"                    | null
        "non-browser clients with no Accept header" | "curl/8.5.0"       | null                     | null
        "an explicitly requested JSON format"       | BROWSER_USER_AGENT | BROWSER_PAGE_LOAD_ACCEPT | "json"
        "an explicitly requested non-HTML format"   | BROWSER_USER_AGENT | BROWSER_PAGE_LOAD_ACCEPT | "csv"
    }

    void 'handleNotFound should render the generic message when the exception is not available'() {
        when:
        controller.handleNotFound()

        then:
        assert response.status == HttpStatus.NOT_FOUND.value()
        assert response.json.errorMessage == "errors.resourceNotFound.message"
    }

    void 'handleNotFound should find the exception when it is wrapped by another exception'() {
        given:
        request.setAttribute("exception", new RuntimeException(new NotFoundException("123", Product)))

        when:
        controller.handleNotFound()

        then:
        assert response.json.errorMessage == "errors.resourceWithIdNotFound.message"
    }

    void 'handleBadRequest should render the localized validation errors as JSON'() {
        given:
        request.setAttribute("exception", new BadRequestException([
                new ObjectError("request", ["error.one"] as String[], null, "Error one"),
                new ObjectError("request", ["error.two"] as String[], null, "Error two"),
        ]))

        when:
        controller.handleBadRequest()

        then:
        assert response.status == HttpStatus.BAD_REQUEST.value()
        assert response.json.errorMessage == "errors.badRequest.message"
        assert response.json.errorMessages == ["error.one", "error.two"]
    }

    void 'handleForbidden should render the access denied page for browser page loads'() {
        given:
        givenBrowserPageLoad()
        request.setAttribute("exception", new ForbiddenException())

        when:
        controller.handleForbidden()

        then:
        assert response.status == HttpStatus.FORBIDDEN.value()
        assert view == "/errors/accessDenied"
    }

    void 'handleForbidden should render JSON for AJAX requests'() {
        given:
        givenBrowserAjaxRequest()
        request.setAttribute("exception", new ForbiddenException())

        when:
        controller.handleForbidden()

        then:
        assert response.status == HttpStatus.FORBIDDEN.value()
        assert response.json.errorMessage == "errors.accessDenied.message"
    }

    void 'handleNotAuthenticated should redirect to the login page for browser page loads'() {
        given:
        givenBrowserPageLoad()
        request.setAttribute("exception", new NotAuthenticatedException())

        when:
        controller.handleNotAuthenticated()

        then:
        assert response.redirectedUrl == "/auth/login"
    }

    void 'handleNotAuthenticated should render JSON for AJAX requests'() {
        given:
        givenBrowserAjaxRequest()
        request.setAttribute("exception", new NotAuthenticatedException())

        when:
        controller.handleNotAuthenticated()

        then:
        assert response.status == HttpStatus.UNAUTHORIZED.value()
        assert response.json.errorMessage == "errors.notAuthenticated.message"
    }

    private void givenBrowserPageLoad() {
        request.addHeader(HttpHeaders.USER_AGENT, BROWSER_USER_AGENT)
        request.addHeader(HttpHeaders.ACCEPT, BROWSER_PAGE_LOAD_ACCEPT)
    }

    private void givenBrowserAjaxRequest() {
        request.addHeader(HttpHeaders.USER_AGENT, BROWSER_USER_AGENT)
        request.addHeader(HttpHeaders.ACCEPT, AXIOS_ACCEPT)
    }
}
