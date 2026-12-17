package org.pih.warehouse.core

import grails.testing.gorm.DataTest
import spock.lang.Specification

import org.pih.warehouse.auth.AuthService

class PersonAuditSpec extends Specification implements DataTest {

    User admin

    User otherAdmin

    void setupSpec() {
        mockDomains(Person, User, Location, LocationRole, Role)
    }

    void setup() {
        admin = createUser('admin')
        otherAdmin = createUser('other.admin')
    }

    void cleanup() {
        new AuthService().setCurrentUser(null)
    }

    void 'creating a person should set createdBy and updatedBy to the current user'() {
        given:
        loginAs(admin)

        when:
        Person person = new Person(firstName: 'John', lastName: 'Doe').save(flush: true, failOnError: true)

        then:
        assert person.createdBy == admin
        assert person.updatedBy == admin
    }

    void 'creating a user should set createdBy and updatedBy to the current user'() {
        given:
        loginAs(admin)

        when:
        User user = createUser('new.user')

        then:
        assert user.createdBy == admin
        assert user.updatedBy == admin
    }

    void 'creating a person without a current user should leave audit fields empty'() {
        when:
        Person person = new Person(firstName: 'John', lastName: 'Doe').save(flush: true, failOnError: true)

        then:
        assert person.createdBy == null
        assert person.updatedBy == null
    }

    void 'editing a person should change only updatedBy'() {
        given:
        loginAs(admin)
        Person person = new Person(firstName: 'John', lastName: 'Doe').save(flush: true, failOnError: true)

        when:
        loginAs(otherAdmin)
        person.firstName = 'Jane'
        person.save(flush: true, failOnError: true)

        then:
        assert person.createdBy == admin
        assert person.updatedBy == otherAdmin
    }

    void 'changing only non-audited user fields should not change updatedBy'() {
        given:
        loginAs(admin)
        User user = createUser('new.user')

        when:
        loginAs(user)
        user.lastLoginDate = new Date()
        user.save(flush: true, failOnError: true)

        then:
        assert user.updatedBy == admin
    }

    void 'changing the default location settings of a user should change updatedBy'() {
        given:
        loginAs(admin)
        User user = createUser('new.user')

        when:
        loginAs(otherAdmin)
        user.rememberLastLocation = true
        user.save(flush: true, failOnError: true)

        then:
        assert user.updatedBy == otherAdmin
    }

    void 'editing a person without a current user should keep the previous updatedBy'() {
        given:
        loginAs(admin)
        Person person = new Person(firstName: 'John', lastName: 'Doe').save(flush: true, failOnError: true)

        when:
        new AuthService().setCurrentUser(null)
        person.firstName = 'Jane'
        person.save(flush: true, failOnError: true)

        then:
        assert person.updatedBy == admin
    }

    void 'audit fields should not be bindable from params'() {
        given:
        Person person = new Person()

        when:
        person.properties = [firstName: 'John', lastName: 'Doe', createdBy: otherAdmin, updatedBy: otherAdmin]

        then:
        assert person.createdBy == null
        assert person.updatedBy == null
    }

    void 'markAsSelfCreated should set audit fields to the user itself'() {
        given:
        User user = createUser('signed.up.user')

        when:
        new UserService().markAsSelfCreated(user)
        user.firstName = 'Changed'
        user.save(flush: true, failOnError: true)

        then:
        assert user.createdBy == user
        assert user.updatedBy == user
    }

    private static User createUser(String username) {
        User user = new User(username: username, password: 'password', firstName: username, lastName: 'Test')
        return user.save(validate: false, flush: true)
    }

    private static void loginAs(User user) {
        new AuthService().setCurrentUser(user)
    }
}
