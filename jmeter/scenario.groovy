import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import java.net.CookieManager
import java.net.CookiePolicy
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit

// Run only against a disposable local database. Each thread owns its cookies and CSRF token.
String phase = Parameters.trim()
String scenario = ctx.threadGroup.name
int index = ctx.threadNum
int count = ctx.threadGroup.numThreads
String base = props.getProperty('baseUrl','http://127.0.0.1:8080').replaceAll('/+$','')
String namespace = 'orbis.jmeter.' + scenario
String user = index % 2 == 0 ? props.getProperty('userA','alice') : props.getProperty('userB','bob')
String password = index % 2 == 0 ? props.getProperty('passwordA','local_alice_password') : props.getProperty('passwordB','local_bob_password')

def expect = { boolean ok, String message -> if (!ok) throw new AssertionError((Object)message) }
def encode = { String value -> URLEncoder.encode(value,'UTF-8') }
def request = { String method, String path, String payload = null, String type = null, Map extra = [:] ->
    HttpClient client = vars.getObject('http') as HttpClient
    def builder = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(90)).header('Accept','application/json')
    if (type) builder.header('Content-Type',type)
    if (vars.get('csrf') && method != 'GET') builder.header(vars.get('csrfHeader'),vars.get('csrf'))
    extra.each { k,v -> builder.header(k as String,v as String) }
    def publisher = payload == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(payload,java.nio.charset.StandardCharsets.UTF_8)
    def response = client.send(builder.method(method,publisher).build(),HttpResponse.BodyHandlers.ofString())
    def json = null
    if (response.body()?.trim()?.startsWith('{') || response.body()?.trim()?.startsWith('[')) json = new JsonSlurper().parseText(response.body())
    [code: response.statusCode(), body: response.body(), json: json, headers: response.headers()]
}
def login = {
    vars.putObject('http',HttpClient.newBuilder().cookieHandler(new CookieManager(null,CookiePolicy.ACCEPT_ALL)).followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(15)).build())
    def page = request('GET','/login')
    def token = page.body =~ /name="_csrf"[^>]*value="([^"]+)"/
    expect(page.code == 200 && token.find(),'Login page / CSRF token missing')
    def result = request('POST','/login','username='+encode(user)+'&password='+encode(password)+'&_csrf='+encode(token.group(1)),'application/x-www-form-urlencoded')
    expect(result.code == 302 && !result.headers.firstValue('location').orElse('').contains('error'),'Login failed for '+user)
    def app = request('GET','/people')
    def t = app.body =~ /name="_csrf"[^>]*content="([^"]+)"/
    def h = app.body =~ /name="_csrf_header"[^>]*content="([^"]+)"/
    expect(app.code == 200 && t.find() && h.find(),'Authenticated shell / CSRF missing')
    vars.put('csrf',t.group(1)); vars.put('csrfHeader',h.group(1))
}
def createPerson = { Map p -> request('POST','/api/people',JsonOutput.toJson(p),'application/json',['Idempotency-Key':UUID.randomUUID().toString()]) }
def createLocation = { Map l -> request('POST','/api/locations',JsonOutput.toJson(l),'application/json') }
def getPeople = { String name ->
    def r=request('GET','/api/people?size=100&name='+encode(name)); expect(r.code==200,'People read failed: '+r.code); r.json.content
}
def getLocations = { -> def r=request('GET','/api/locations'); expect(r.code==200,'Locations read failed'); r.json }
def getHistory = { ->
    def rows=[]; def p=0; def scope=false; boolean last=false
    while(!last) { def r=request('GET','/api/imports?size=100&page='+p++); expect(r.code==200,'History failed'); scope=r.json.allUsers; rows.addAll(r.json.operations.content); last=r.json.operations.last; expect(p<200,'Too many history pages') }
    [allUsers:scope, rows:rows]
}
def input = { String name, int x, Map overrides=[:] -> [name:name,coordinateX:x,coordinateY:0.0,eyeColor:'BLUE',hairColor:'RED',locationId:null,height:180.0,weight:75.0,nationality:'USA'] + overrides }
def record = { Map p, Map loc=null ->
    String s='\n[[people]]\nname = '+JsonOutput.toJson(p.name)+'\nheight = '+p.height+'\nweight = '+p.weight+'\n'
    ['eyeColor','hairColor','nationality'].each { k -> if(p[k]!=null) s+=k+' = '+JsonOutput.toJson(p[k])+'\n' }
    s+='[people.coordinates]\nx = '+p.coordinateX+'\ny = '+p.coordinateY+'\n'
    if(loc!=null){s+='[people.location]\nx = '+loc.x+'\ny = '+loc.y+'\n';if(loc.name!=null)s+='name = '+JsonOutput.toJson(loc.name)+'\n'}
    s
}
def importFile = { String name, String toml ->
    String boundary='orbis'+UUID.randomUUID().toString().replace('-','')
    String payload='--'+boundary+'\r\nContent-Disposition: form-data; name="file"; filename="'+name+'"\r\nContent-Type: application/toml\r\n\r\n'+toml+'\r\n--'+boundary+'--\r\n'
    request('POST','/api/imports',payload,'multipart/form-data; boundary='+boundary)
}
def waitFor = { CyclicBarrier barrier -> barrier.await(120,TimeUnit.SECONDS) }
try {
    if (phase == 'prepare') {
        if (index == 0) {
            // Distinct namespace for every group and run; no deletion of non-test data.
            def shared = new ConcurrentHashMap()
            shared.put('barrier',new CyclicBarrier(count)); shared.put('results',new ConcurrentHashMap())
            shared.put('prefix','jm-'+UUID.randomUUID().toString().substring(0,12))
            shared.put('x',1000000 + new Random().nextInt(1000000)*1000)
            props.put(namespace,shared)
        }
        int tries=0; while(props.get(namespace)==null && tries++<200){Thread.sleep(50)}
        def state=props.get(namespace); expect(state!=null,'Shared state not initialized')
        login()
        if(index==0){
            String name=state.prefix; int x=state.x
            if(scenario in ['update_same','delete_same','update_delete']) {
                def r=createPerson(input(name,x)); expect(r.code==201,'Setup create failed: '+r.body)
                def p=request('GET','/api/people/'+r.json.id); expect(p.code==200,'Setup read failed');state.put('person',p.json)
            }
            if(scenario=='reassign_locations'){
                def locs=(0..2).collect { n->def r=createLocation([x:x+n*10,y:0.0,name:name+'-loc'+n]);expect(r.code==201,'Setup location failed: '+r.body);r.json.id}
                state.put('locs',locs)
                (0..1).each { n->def r=createPerson(input(name,x+100+n,[locationId:locs[n],hairColor:null]));expect(r.code==201,'Setup person failed: '+r.body) }
            }
        }
        waitFor(state.barrier)
        SampleResult.setResponseCode('200'); SampleResult.setResponseMessage('Authenticated and prepared'); SampleResult.setSuccessful(true)
    } else if (phase == 'action') {
        def state=props.get(namespace);expect(state!=null,'No state');String name=state.prefix; int x=state.x
        def r; Map p; String filename=name+'-'+index+'.toml'
        waitFor(state.barrier) // Synchronise the conflicting requests, not just the start of the thread.
        switch(scenario) {
            case 'create_distinct': r=createPerson(input(name+'-'+index,x+index)); break
            case 'create_identity': r=createPerson(input(name,x+index)); break
            case 'create_space': r=createPerson(input(name+'-'+index,x)); break
            case 'location_unique': r=createLocation([x:x+index,y:0.0,name:name]); break
            case 'update_same':
            case 'update_delete':
                def original=state.person
                if(scenario=='update_delete' && index!=0) r=request('DELETE','/api/people/'+original.id)
                else { p=input(name+'-edit'+index,x,[version:original.version]);r=request('PUT','/api/people/'+original.id,JsonOutput.toJson(p),'application/json') };break
            case 'delete_same':r=request('DELETE','/api/people/'+state.person.id);break
            case 'import_distinct':
            case 'history_roles':
                r=importFile(filename,'schemaVersion = 1\n'+record(input(name+'-'+index,x+index*10),[x:x+index*10,y:10.0,name:name+'-loc-'+index])+record(input(name+'-second-'+index,x+index*10+1)));break
            case 'import_rollback':
                p=input(name+'-'+index,x+index*10);def loc=[x:x+index*10,y:10.0,name:name+'-loc-'+index]
                r=importFile(filename,'schemaVersion = 1\n'+record(p,loc)+record(p,loc));break
            case 'import_validation':
                p=input(name+'-'+index,x+index*10,[height:-1.0]);r=importFile(filename,'schemaVersion = 1\n'+record(p));break
            case 'import_same':
                r=importFile(filename,'schemaVersion = 1\n'+record(input(name,x),[x:x,y:10.0,name:name+'-loc'])+record(input(name+'-second',x+1)));break
            case 'import_vs_create':
                if(index==0) r=importFile(filename,'schemaVersion = 1\n'+record(input(name,x))+record(input(name+'-second',x+1)))
                else r=createPerson(input(name,x));break
            case 'reassign_locations':
                if(index>=2){r=[code:204,body:'not participating',json:null];break}
                r=request('DELETE','/api/locations/'+state.locs[index]+'?replacementLocationId='+state.locs[2]);break
            default:throw new IllegalArgumentException(scenario)
        }
        state.results.put(index,[code:r.code,json:r.json,body:r.body,user:user,filename:filename])
        SampleResult.setResponseCode(r.code.toString()); SampleResult.setResponseMessage('HTTP '+r.code)
        SampleResult.setResponseData(r.body?.toString()?:'', 'UTF-8')
        expect(r.code in [200,201,204,404,409,422],'Unexpected HTTP '+r.code+': '+r.body)
        SampleResult.setSuccessful(true)
    } else if(phase=='verify') {
        def state=props.get(namespace);waitFor(state.barrier);String name=state.prefix;int x=state.x
        if(index==0){
            def results=state.results; expect(results.size()==count,'Missing action results')
            def codes=results.values()*.code;int created=codes.count{it==201}
            switch(scenario){
                case 'create_distinct':expect(created==count && (0..<count).every{getPeople(name+'-'+it).size()==1},'Not all distinct persons created: '+codes);break
                case 'create_identity':expect(created==1 && codes.count{it==409}==count-1 && getPeople(name).size()==1,'Identity uniqueness violated: '+codes);break
                case 'create_space':expect(created==1 && codes.count{it==409}==count-1 && (0..<count).sum{getPeople(name+'-'+it).size()}==1,'Point uniqueness violated: '+codes);break
                case 'location_unique':expect(created==1 && codes.count{it==409}==count-1 && getLocations().count{it.name==name}==1,'Location sector uniqueness violated: '+codes);break
                case 'update_same':
                    expect(codes.count{it==200}==1 && codes.count{it==409}==count-1,'Lost update: '+codes)
                    def p=request('GET','/api/people/'+state.person.id);def winner=results.find{it.value.code==200}.key
                    expect(p.code==200 && p.json.name==name+'-edit'+winner && p.json.version==state.person.version+1,'Wrong persisted version');break
                case 'delete_same':expect(codes.every{it in [204,409]} && codes.contains(204) && request('GET','/api/people/'+state.person.id).code==404,'Delete race failed: '+codes);break
                case 'update_delete':expect(results[0].code in [200,404,409] && (1..<count).every{results[it].code in [204,409]} && request('GET','/api/people/'+state.person.id).code==404,'Update/delete inconsistency: '+codes);break
                case 'import_distinct':
                case 'history_roles':expect(created==count && (0..<count).every{getPeople(name+'-'+it).size()==1 && getPeople(name+'-second-'+it).size()==1},'Successful imports missing: '+codes);break
                case 'import_rollback':
                case 'import_validation':expect(codes.every{it==(scenario=='import_rollback'?409:422)} && (0..<count).every{getPeople(name+'-'+it).isEmpty()} && !getLocations().any{it.name?.startsWith(name+'-loc-')},'Import did not roll back all records/locations: '+codes);break
                case 'import_same':expect(created==1 && codes.count{it==409}==count-1 && getPeople(name).size()==1 && getPeople(name+'-second').size()==1 && getLocations().count{it.name==name+'-loc'}==1,'Duplicate import / partial result: '+codes);break
                case 'import_vs_create':expect(created==1 && codes.count{it==409}==count-1 && getPeople(name).size()==1 && getPeople(name+'-second').size()==(results[0].code==201?1:0),'Import/create race: '+codes);break
                case 'reassign_locations':
                    expect([results[0].code,results[1].code].sort()==[204,409],'Reassignment race: '+codes)
                    def persons=getPeople(name);expect(persons.size()==2 && persons.count{it.location.id==state.locs[2]}==1,'Reassignment not atomic');break
            }
        }
        if(scenario.startsWith('import_') || scenario=='history_roles'){
            def history=getHistory();boolean admin=index%2==0
            expect(history.allUsers==admin,'Role scope wrong for '+user)
            if(!admin)expect(history.rows.every{it.username==user},'User can see foreign history')
            def own=state.results[index]
            if(own.json?.status){
                def entry=history.rows.find{it.id==own.json.id}
                expect(entry!=null && entry.username==user && entry.status==own.json.status,'History result missing')
                expect(entry.status=='SUCCESS' ? entry.importedCount==2 : entry.importedCount==null,'Invalid import counter')
            }
            if(admin && index==0){
                state.results.values().findAll{it.json?.status}.each{row->expect(history.rows.any{it.id==row.json.id && it.username==row.user},'Admin cannot see another import')}
            }
        }
        SampleResult.setResponseCode('200');SampleResult.setResponseMessage('Invariants verified');SampleResult.setSuccessful(true)
    }
} catch(Throwable ex) {
    SampleResult.setSuccessful(false);SampleResult.setResponseCode('ASSERTION');SampleResult.setResponseMessage(ex.message ?: ex.class.name)
    SampleResult.setResponseData(ex.toString(),'UTF-8');log.error(scenario+' '+phase+' thread '+index,ex)
}
