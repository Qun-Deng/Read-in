import test from 'node:test'
import assert from 'node:assert/strict'
import {coverage,retrieval} from './metrics.mjs'

const cases=new Map([['cross-01',{expect:{evidence:['1:2','2:3']}}]])
test('duplicate, unauthorized and unhydrated positions never complete citations',()=>{
  const item={label:'C1',type:'PASSAGE',allowed:true,hydrated:true,bookId:1,chunk:2}
  const other={...item,bookId:2,chunk:3,label:'C2'}
  const raw={evidence:[item,item,{...other,allowed:false},{...other,hydrated:false}],
    citations:[{label:'C1'},{label:'C2'}]}
  const {all}=coverage([{id:'cross-01',status:'DONE',raw}],cases)
  assert.deepEqual(all,{n:1,registered:{any:1,full:1},hydrated:{any:1,full:0},cited:{any:1,full:0}})
})
test('partial recall is not full coverage and interrupted arms are rejected',()=>{
  const row={id:'cross-01',status:'DONE',retrieval:{recall:.5,rr:1,hit:1}}
  assert.deepEqual(retrieval([row],cases).multi,{n:1,full:0})
  assert.throws(()=>retrieval([row,row],cases))
  assert.throws(()=>retrieval([{...row,status:'ERROR'}],cases))
})
