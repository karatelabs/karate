Feature: customers over SOAP, asserted the way a tester who knows JSON would

  Background:
    * url 'http://localhost:' + karate.properties['soap.port']
    * configure xmlNamespaceAware = karate.properties['soap.namespaceAware'] == 'true'

  Scenario Outline: customers by name from the <stack> service
    Given path '<stack>'
    And request
      """
      <soapenv:Envelope xmlns:soapenv="http://schemas.xmlsoap.org/soap/envelope/" xmlns:c="urn:customer">
        <soapenv:Body><c:getCustomersByName><name>Smith</name></c:getCustomersByName></soapenv:Body>
      </soapenv:Envelope>
      """
    When soap action 'urn:customer/getCustomersByName'
    Then status 200

    # one value at a time, by path
    And match response.Envelope.Body.getCustomersByNameResponse.return[0].name == 'Smith'
    And match response.Envelope.Body.getCustomersByNameResponse.return[0].customerId == 3
    And match response.Envelope.Body.getCustomersByNameResponse.return[1].balance == 1250.5
    And match response.Envelope.Body.getCustomersByNameResponse.return[1].active == false
    And match response.Envelope.Body.getCustomersByNameResponse.return == '#[2]'
    And match response.Envelope.Body.getCustomersByNameResponse.return[0].middleName == '#notpresent'

    # a date that is not set is nil, which is null
    And match response.Envelope.Body.getCustomersByNameResponse.return[0].closedOn == null
    And match response.Envelope.Body.getCustomersByNameResponse.return[1].closedOn == '#notnull'

    # every customer, by JsonPath
    And match $..return[*].name == ['Smith', 'Smith']
    And match $..return[*].customerId == [3, 7]
    And match each $..return[*] contains { name: 'Smith', customerId: '#number', active: '#boolean' }
    And match each response..return[*] == { customerId: '#number', name: '#string', type: '#regex BUSINESS|PERSON', balance: '#number', active: '#boolean', closedOn: '##string', orders: '##object' }

    # one customer as an object, repeated elements as a list
    And match response.Envelope.Body.getCustomersByNameResponse.return[0] ==
      """
      {
        customerId: 3,
        name: 'Smith',
        type: 'BUSINESS',
        balance: 0,
        active: true,
        closedOn: null,
        orders: { order: [ { _: 'laptop', '@': { id: 'o-1' } }, { _: 'dock', '@': { id: 'o-2' } } ] }
      }
      """
    And match response.Envelope.Body.getCustomersByNameResponse.return contains { customerId: 7, name: 'Smith', type: 'PERSON', balance: 1250.5, active: false, closedOn: '2024-01-31', orders: null }

    # the whole response, as much of it as matters
    And match response contains deep { Envelope: { Body: { getCustomersByNameResponse: { return: [ { type: 'PERSON', balance: 1250.5 } ] } } } }
    And match response == { Envelope: { Body: { getCustomersByNameResponse: { return: '#[2]' } } } }

    # the customers lifted out with an XPath are still XML
    * def customers = get response //*[local-name()='return']
    And match each customers contains { name: 'Smith', customerId: '#number' }
    And match customers[0] contains { closedOn: '#null', type: 'BUSINESS' }
    And match customers[1] contains { closedOn: '#notnull', orders: '#null' }

    Examples:
      | stack |
      | cxf   |
      | wcf   |
