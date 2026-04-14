// CloudFront Function (viewer request) on the S3 behaviour only (AWS-04).
// A path whose last segment has no file extension is a client-side route of the SPA
// (/bookings/123, /admin/audit): serve index.html. Files (/assets/index-abc.js) pass through.
// The /api/* behaviour never runs this function, so API 403/404 responses stay Problem Details.
function handler(event) {
  var request = event.request;
  var last = request.uri.split('/').pop();
  if (last.indexOf('.') === -1) {
    request.uri = '/index.html';
  }
  return request;
}
