
/*global source */

(function () {
	var escapeStringValue = require('auth/queryFilter').escapeStringValue,
	    map = {"_queryFilter": 'userName eq "' + escapeStringValue(source.userName) + '"'};
    
    return map;
}());