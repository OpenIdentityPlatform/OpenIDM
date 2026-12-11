
/*global source */

(function () {
	var escapeStringValue = require('auth/queryFilter').escapeStringValue,
	    map = {"_queryFilter": 'name eq "' + escapeStringValue(source.userName) + '"'};
    
    return map;
}());