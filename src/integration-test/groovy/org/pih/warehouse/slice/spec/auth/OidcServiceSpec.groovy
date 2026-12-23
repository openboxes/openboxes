package org.pih.warehouse.slice.spec.auth

import grails.core.GrailsApplication
import grails.gorm.transactions.Rollback
import org.springframework.beans.factory.annotation.Autowired

import org.pih.warehouse.auth.OidcLoginException
import org.pih.warehouse.auth.OidcService
import org.pih.warehouse.common.base.IntegrationSpec
import org.pih.warehouse.core.Role
import org.pih.warehouse.core.RoleType
import org.pih.warehouse.core.User

/**
 * Runs OidcService's user lookup and provisioning against a real database,
 * where the unit tests only use GORM's in-memory store.
 */
class OidcServiceSpec extends IntegrationSpec {

    @Autowired
    OidcService oidcService

    @Autowired
    GrailsApplication grailsApplication

    void cleanup() {
        grailsApplication.config.openboxes.security.oidc.autoProvision.enabled = false
        grailsApplication.config.openboxes.security.oidc.autoProvision.allowedDomains = ""
        grailsApplication.config.openboxes.security.oidc.autoProvision.defaultRoles = ""
    }

    private static String randomEmail() {
        return "oidc-${UUID.randomUUID().toString().take(8)}@Example.org"
    }

    @Rollback
    void "findOrProvisionUser matches the user by email address, ignoring case"() {
        given:
        String email = randomEmail()
        User user = new User(username: email, email: email, firstName: "Ada", lastName: "Lovelace",
                password: "secret123", passwordConfirm: "secret123", active: true).save(flush: true, failOnError: true)
        new User(username: randomEmail(), email: randomEmail(), firstName: "Grace", lastName: "Hopper",
                password: "secret123", passwordConfirm: "secret123", active: true).save(flush: true, failOnError: true)

        expect:
        oidcService.findOrProvisionUser([email: email.toUpperCase(), email_verified: true]).id == user.id
    }

    @Rollback
    void "findOrProvisionUser saves an auto-provisioned user with the default roles"() {
        given:
        String email = randomEmail()
        Role browser = Role.findByRoleType(RoleType.ROLE_BROWSER) ?:
                new Role(roleType: RoleType.ROLE_BROWSER, name: "Browser").save(flush: true, failOnError: true)
        grailsApplication.config.openboxes.security.oidc.autoProvision.enabled = true
        grailsApplication.config.openboxes.security.oidc.autoProvision.defaultRoles = "ROLE_BROWSER"

        when:
        User user = oidcService.findOrProvisionUser(
                [email: email, email_verified: true, given_name: "Grace", family_name: "Hopper"])

        then:
        User saved = User.get(user.id)
        saved.username == email
        saved.active
        saved.roles*.id == [browser.id]
    }

    // Not @Rollback: the account must survive the service's own transaction, which ends with an exception
    void "findOrProvisionUser keeps an inactive auto-provisioned user for an administrator to activate"() {
        given:
        String email = randomEmail()
        grailsApplication.config.openboxes.security.oidc.autoProvision.enabled = true
        grailsApplication.config.openboxes.security.oidc.autoProvision.defaultRoles = ""

        when:
        oidcService.findOrProvisionUser([email: email, email_verified: true, given_name: "Grace", family_name: "Hopper"])

        then:
        OidcLoginException e = thrown()
        e.messageCode == "auth.accountRequestUnderReview.message"

        and:
        User.withNewTransaction {
            User saved = User.findByUsername(email)
            assert saved
            assert saved.active == Boolean.FALSE
            true
        }

        cleanup:
        User.withNewTransaction {
            User.findByUsername(email)?.delete(flush: true)
        }
    }

    @Rollback
    void "findOrProvisionUser refuses an unknown user when auto-provisioning is disabled"() {
        when:
        oidcService.findOrProvisionUser([email: randomEmail(), email_verified: true])

        then:
        OidcLoginException e = thrown()
        e.messageCode == "auth.oidc.userNotFound.message"
    }
}
