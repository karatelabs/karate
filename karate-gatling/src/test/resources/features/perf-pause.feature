Feature: A request to a URI that has a pause configured

  Scenario: the time just before the request is an event
    * url baseUrl
    * path 'cats'
    * def now = Date.now()
    * karate.capturePerfEvent('before', now, now)
    * method get
    * status 200
